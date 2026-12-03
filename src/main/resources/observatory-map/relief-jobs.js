/**
 * Relief mesh jobs on a small pool of module workers (relief-worker.js), off the page's main thread.
 *
 * The renderer asks for the meshes it wants on every render pass, most urgent first. Each key (a
 * tile, a surface batch, an archive region) has at most one current job. Asking again with
 * changed inputs replaces it. A waiting job the latest pass did not ask for is cancelled, and the
 * result of a replaced or no longer wanted job is discarded on arrival, so a stale mesh never
 * replaces a newer one. Only a couple of jobs are posted to each worker at a time, so the rest of
 * the queue can still be reordered or cancelled as the camera moves.
 *
 * If no worker starts, or one fails to load or to build a job, `available` turns false for good
 * and the renderer meshes on the page as it did without workers.
 */

/** Jobs posted ahead to each worker: one building and one waiting, so a worker never idles for a round trip. */
const POSTED_PER_WORKER = 2;

/** Two workers with four or more cores, otherwise one. */
export function workerCount(cores = globalThis.navigator?.hardwareConcurrency) {
    return cores >= 4 ? 2 : 1;
}

function moduleWorker() {
    // Resolved against this module, so a browser bundle generation loads its own worker.
    return new Worker(new URL("./relief-worker.js", import.meta.url), { type: "module", name: "Observatory relief" });
}

export class MeshJobs {
    /**
     * @param {object} [options]
     * @param {() => Worker} [options.create] starts one worker; throwing selects page meshing
     * @param {number} [options.count] workers to start
     * @param {() => void} [options.notify] called after a wanted mesh was accepted, and when meshing returns to the page
     */
    constructor({ create = moduleWorker, count = workerCount(), notify = () => {} } = {}) {
        this.notify = notify;
        this.jobs = new Map();
        this.posted = new Map();
        this.queue = [];
        this.workers = [];
        this.pass = 0;
        this.order = 0;
        this.nextId = 1;
        this.failed = false;
        try {
            for (let index = 0; index < count; index++) this.workers.push(this.connect(create()));
        } catch {
            this.stop();
        }
        if (!this.workers.length) this.failed = true;
    }

    connect(worker) {
        const slot = { worker, posted: 0 };
        worker.onmessage = event => this.receive(slot, event.data);
        // The worker could not load (blocked by policy, missing, no module workers) or read a message.
        worker.onerror = event => {
            event?.preventDefault?.();
            this.fail();
        };
        worker.onmessageerror = () => this.fail();
        return slot;
    }

    /** Whether workers build meshes. Once false it stays false, and the page builds them. */
    get available() {
        return !this.failed;
    }

    /** Jobs the latest pass asked for that have not delivered a mesh yet. */
    get pending() {
        let count = 0;
        for (const job of this.jobs.values()) if (job.wanted === this.pass) count++;
        return count;
    }

    /** Starts a render pass. A waiting job not asked for again before `end` is cancelled. */
    begin() {
        this.pass++;
        this.order = 0;
    }

    /** The current job for `key`, if any. Its `signature` describes the inputs it was requested with. */
    find(key) {
        return this.jobs.get(key);
    }

    /** Keeps `job` for this pass at `priority`: lower first, then in the order asked. */
    want(job, priority = 0) {
        job.wanted = this.pass;
        job.priority = priority;
        job.order = this.order++;
        return job;
    }

    /**
     * Asks for a new mesh for `key` and replaces its current job. `build()` creates the worker job
     * when it is posted. `accept(data, signature)` receives the result only if the latest pass
     * still asked for this request.
     */
    request(key, signature, priority, build, accept) {
        const job = { key, signature, build, accept, id: 0, wanted: 0, priority: 0, order: 0 };
        this.jobs.set(key, job);
        return this.want(job, priority);
    }

    /** Ends a pass: cancels waiting jobs it did not ask for and posts the most urgent ones. */
    end() {
        for (const [key, job] of this.jobs) if (!job.id && job.wanted !== this.pass) this.jobs.delete(key);
        // The pass's waiting jobs, sorted last-first so that pop() takes the most urgent one.
        this.queue = [...this.jobs.values()].filter(job => !job.id).sort((a, b) => b.priority - a.priority || b.order - a.order);
        this.post();
    }

    post() {
        if (this.failed) return;
        for (const slot of this.workers) {
            while (slot.posted < POSTED_PER_WORKER) {
                let job = this.queue.pop();
                // A job replaced since the pass ended is no longer current.
                while (job && (job.id || this.jobs.get(job.key) !== job)) job = this.queue.pop();
                if (!job) return;
                job.id = this.nextId++;
                try {
                    slot.worker.postMessage({ id: job.id, job: job.build() });
                } catch {
                    this.fail();
                    return;
                }
                job.build = null;
                slot.posted++;
                this.posted.set(job.id, job);
            }
        }
    }

    receive(slot, { id, data, error }) {
        if (this.failed) return;
        if (error !== undefined) {
            this.fail();
            return;
        }
        const job = this.posted.get(id);
        if (!job) return;
        slot.posted--;
        this.posted.delete(id);
        const current = this.jobs.get(job.key) === job;
        if (current) this.jobs.delete(job.key);
        this.post();
        // A replaced job, or one the latest pass did not ask for, is stale.
        if (current && job.wanted === this.pass) {
            job.accept(data, job.signature);
            this.notify();
        }
    }

    /** Stops the workers for good and asks for a pass, which then meshes on the page. */
    fail() {
        if (this.failed) return;
        this.stop();
        this.notify();
    }

    stop() {
        this.failed = true;
        for (const { worker } of this.workers) {
            worker.onmessage = worker.onerror = worker.onmessageerror = null;
            worker.terminate();
        }
        this.workers = [];
        this.jobs.clear();
        this.posted.clear();
        this.queue = [];
    }
}
