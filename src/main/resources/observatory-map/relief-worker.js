/**
 * Relief mesh worker. Builds one job per message with the shared builders (relief-mesh.js) and
 * transfers the vertex buffers back. Jobs are self-contained: the page sends the tile data and the
 * texture layer mapping it requested with, so a result never depends on later material changes.
 */
import { meshTransfers, runMeshJob } from "./relief-mesh.js";

self.onmessage = ({ data: { id, job } }) => {
    let data;
    try {
        data = runMeshJob(job);
    } catch (error) {
        self.postMessage({ id, error: String(error?.message ?? error) });
        return;
    }
    self.postMessage({ id, data }, meshTransfers(data));
};
