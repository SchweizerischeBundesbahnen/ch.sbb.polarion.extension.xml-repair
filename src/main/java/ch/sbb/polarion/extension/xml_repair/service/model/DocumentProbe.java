package ch.sbb.polarion.extension.xml_repair.service.model;

import com.polarion.alm.tracker.model.IModule;
import com.polarion.core.util.logging.Logger;
import com.polarion.platform.security.PermissionDeniedException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * What Polarion returns for a document location, and what is wrong with that document. When Polarion data is
 * out of sync with the repository, Polarion may return a document which no longer exists there.
 *
 * @param readable     false if the current user cannot read the document
 * @param dataFailures the checks of the document data which fail, as short phrases
 */
public record DocumentProbe(@Nullable String space, @Nullable String name, @Nullable String revision, boolean readable,
                            @NotNull List<String> dataFailures) {

    static final String LOCATION_UNREADABLE = "its location cannot be read";
    static final String REVISION_UNREADABLE = "its revision cannot be read";
    static final String UNRESOLVABLE = "it is unresolvable";
    static final String PERMISSIONS_UNCHECKABLE = "its permissions cannot be checked";
    static final String CONTENT_UNREADABLE = "its content cannot be loaded";
    static final String NOT_READABLE = "the current user cannot read it";
    private static final int MAX_DETAIL_LENGTH = 200;
    private static final Logger logger = Logger.getLogger(DocumentProbe.class);

    /**
     * Probes the module Polarion returns. A broken module never throws here: its failures are recorded instead.
     */
    public static @NotNull DocumentProbe of(@NotNull IModule module) {
        return new Prober(module).probe();
    }

    public @NotNull DocumentLocation location() {
        return new DocumentLocation(space, name);
    }

    public boolean passed() {
        return readable && dataFailures.isEmpty();
    }

    /**
     * True if the current user cannot read the document, while its data shows no failure.
     */
    public boolean unreadableOnly() {
        return !readable && dataFailures.isEmpty();
    }

    /**
     * True if a link to the requested location opens this document.
     */
    public boolean confirms(@NotNull String requestedSpace, @NotNull String requestedName, @Nullable String requestedRevision) {
        if (!passed()) {
            return false;
        }
        // Polarion opens a pinned link from the history of the document, even if it sat in another space at that revision.
        // A moved or renamed document comes back from its new location, while a link to the old one is broken all the same.
        return requestedRevision != null || location().equals(new DocumentLocation(requestedSpace, requestedName));
    }

    /**
     * What is wrong with the document, as one phrase: "a", "a and b", "a, b and c".
     */
    public @NotNull String describeFailures() {
        List<String> failures = new ArrayList<>(dataFailures);
        if (!readable) {
            failures.add(NOT_READABLE);
        }
        return joinPhrases(failures);
    }

    private static @NotNull String joinPhrases(@NotNull List<String> phrases) {
        if (phrases.size() < 2) {
            return String.join("", phrases);
        }
        return String.join(", ", phrases.subList(0, phrases.size() - 1)) + " and " + phrases.getLast();
    }

    private static final class Prober {

        private final IModule module;
        private final Set<String> dataFailures = new LinkedHashSet<>();
        private boolean readable = true;

        private Prober(@NotNull IModule module) {
            this.module = module;
        }

        private @NotNull DocumentProbe probe() {
            String space = read(module::getModuleFolder, LOCATION_UNREADABLE);
            String name = read(module::getModuleName, LOCATION_UNREADABLE);
            String revision = read(module::getRevision, REVISION_UNREADABLE);
            check(() -> !module.isUnresolvable(), UNRESOLVABLE);
            if (Boolean.FALSE.equals(read(() -> module.can().read(), PERMISSIONS_UNCHECKABLE))) {
                readable = false;
            }
            // forces loading from the repository, which fails for a document gone from there
            check(() -> {
                module.getHomePageContent();
                module.getCreated();
                return true;
            }, CONTENT_UNREADABLE);
            return new DocumentProbe(space, name, revision, readable, List.copyOf(dataFailures));
        }

        private void check(@NotNull BooleanSupplier passes, @NotNull String dataFailure) {
            if (Boolean.FALSE.equals(read(passes::getAsBoolean, dataFailure))) {
                dataFailures.add(dataFailure);
            }
        }

        private <T> @Nullable T read(@NotNull Supplier<T> getter, @NotNull String dataFailure) {
            try {
                return getter.get();
            } catch (PermissionDeniedException e) {
                logger.debug("Document probe: %s, the current user cannot read it".formatted(dataFailure), e);
                readable = false;
            } catch (RuntimeException e) {
                logger.warn("Document probe: %s".formatted(dataFailure), e);
                dataFailures.add("%s: %s".formatted(dataFailure, describe(e)));
            }
            return null;
        }

        private static @NotNull String describe(@NotNull RuntimeException e) {
            String message = e.getMessage();
            if (message == null || message.isBlank()) {
                return e.getClass().getSimpleName();
            }
            // a trailing period would run into the period of the sentence the detail is put in
            String firstLine = message.strip().lines().findFirst().orElse("").strip();
            while (firstLine.endsWith(".")) {
                firstLine = firstLine.substring(0, firstLine.length() - 1);
            }
            if (firstLine.isEmpty()) {
                return e.getClass().getSimpleName();
            }
            String detail = firstLine.length() > MAX_DETAIL_LENGTH ? firstLine.substring(0, MAX_DETAIL_LENGTH) + "..." : firstLine;
            return "%s: %s".formatted(e.getClass().getSimpleName(), detail);
        }
    }
}
