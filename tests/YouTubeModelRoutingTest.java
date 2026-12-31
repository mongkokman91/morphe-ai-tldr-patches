package app.template.extension;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;

public final class YouTubeModelRoutingTest {
    private static int checks;
    private static final String F = YouTubeModelRouting.DEFAULT;
    private static final String G = YouTubeModelRouting.GEMMA;
    private static final String H = YouTubeModelRouting.HYDROGEN;
    private static final String HE = YouTubeModelRouting.HELIUM;

    private static void eq(Object actual, Object expected) {
        checks++;
        if (!expected.equals(actual))
            throw new AssertionError("Expected " + expected + ", got " + actual);
    }

    private static List<String> simulate(String preferred, boolean home, String success) {
        List<String> attempts = new ArrayList<>();
        for (String model : YouTubeModelRouting.chain(preferred, home)) {
            attempts.add(model); // simulated timeout/403 on all models except success
            if (model.equals(success)) return attempts;
        }
        attempts.add("qwen-phone");
        return attempts;
    }

    public static void main(String[] args) {
        eq(F, "gemini-3.5-flash-lite");
        eq(YouTubeModelRouting.migrate(H, false), F);
        eq(YouTubeModelRouting.migrate(HE, false), F);
        eq(YouTubeModelRouting.migrate(G, false), G);
        eq(YouTubeModelRouting.migrate(null, false), F);
        eq(YouTubeModelRouting.migrate("retired-model", true), F);
        eq(YouTubeModelRouting.migrate(H, true), H);
        eq(YouTubeModelRouting.migrate(HE, true), HE);
        eq(YouTubeModelRouting.chain(F, false), Arrays.asList(F, G));
        eq(YouTubeModelRouting.chain(F, true), Arrays.asList(F, G));
        eq(YouTubeModelRouting.chain(HE, false), Arrays.asList(HE, F, G));
        eq(YouTubeModelRouting.chain(H, false), Arrays.asList(H, F, G));
        eq(YouTubeModelRouting.chain(HE, true), Arrays.asList(F, G));
        eq(YouTubeModelRouting.chain(H, true), Arrays.asList(F, G));
        eq(YouTubeModelRouting.chain(G, false), Arrays.asList(G, F));
        eq(simulate(F, false, F), Arrays.asList(F));
        eq(simulate(F, true, G), Arrays.asList(F, G));
        eq(simulate(F, false, "none"), Arrays.asList(F, G, "qwen-phone"));
        eq(simulate(HE, false, F), Arrays.asList(HE, F));
        eq(simulate(HE, true, F), Arrays.asList(F));
        System.out.println("Passed " + checks + " model-routing simulations");
    }
}
