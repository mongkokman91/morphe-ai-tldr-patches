package app.template.extension;

import java.util.ArrayList;
import java.util.List;

/** Shared routing for manual and automatic YouTube comment recaps. */
final class YouTubeModelRouting {
    static final String DEFAULT = "gemini-3.5-flash-lite";
    static final String GEMMA = "gemma-3-27b-it";
    static final String HYDROGEN = "gemini-4-hydrogen";
    static final String HELIUM = "gemini-helium";

    private YouTubeModelRouting() {}

    static String[] choices() {
        return new String[] { DEFAULT, GEMMA, HELIUM, HYDROGEN };
    }

    static boolean isAdvanced(String model) {
        return HYDROGEN.equals(model) || HELIUM.equals(model);
    }

    static String migrate(String saved, boolean migrated) {
        if (DEFAULT.equals(saved) || GEMMA.equals(saved)) return saved;
        if (migrated && isAdvanced(saved)) return saved;
        return DEFAULT;
    }

    static List<String> chain(String preferred, boolean automaticHome) {
        String primary = migrate(preferred, true);
        if (automaticHome && isAdvanced(primary)) primary = DEFAULT;
        List<String> out = new ArrayList<>();
        out.add(primary);
        if (!out.contains(DEFAULT)) out.add(DEFAULT);
        if (!out.contains(GEMMA)) out.add(GEMMA);
        return out;
    }
}
