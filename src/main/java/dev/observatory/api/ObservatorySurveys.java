package dev.observatory.api;

import dev.observatory.control.survey.SurveyService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/**
 * Area surveys on a running Observatory server: Observatory flies an airship over a rectangle, leg by leg, by sending
 * {@code flight.goto} commands to the craft's controller through {@link ObservatoryShipControl}, until the browser map
 * has saved terrain detail for every chunk. See {@link AreaSurveys} for the rules.
 *
 * <p>Java callers are trusted server-side code, like management-link holders. Any thread may call these methods.
 * Surveys live in memory and end when the server stops. Invalid requests throw {@link IllegalArgumentException}; a
 * request the current state does not allow throws {@link AreaSurveys.Refused}.
 */
public interface ObservatorySurveys {
    static Optional<ObservatorySurveys> forServer(MinecraftServer server) {
        return SurveyService.surveys(server).map(surveys -> surveys);
    }

    /**
     * Starts a survey of the craft, replacing any earlier one. Needs telemetry for the craft, a controller that
     * supports {@code flight.goto}, and the browser map, whose saved detail shows which chunks are done.
     */
    AreaSurveys.Survey start(UUID airshipId, AreaSurveys.Request request);

    /** The craft's current or latest survey. */
    Optional<AreaSurveys.Survey> survey(UUID airshipId);

    /** Every running, paused or retained survey. */
    List<AreaSurveys.Survey> surveys();

    /** The lane spacing a survey of this craft would use now, and the craft's altitude when known. */
    AreaSurveys.Suggestion suggest(UUID airshipId);

    /** Pauses the craft's survey and asks its controller to hold position when it can. */
    AreaSurveys.Survey pause(UUID airshipId);

    /** Resumes a paused survey. It sends the current leg again on the next update. */
    AreaSurveys.Survey resume(UUID airshipId);

    /** Ends the craft's survey and asks its controller to hold position when the survey was flying. */
    AreaSurveys.Survey cancel(UUID airshipId);
}
