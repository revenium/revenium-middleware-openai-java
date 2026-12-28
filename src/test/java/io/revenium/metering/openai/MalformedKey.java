package io.revenium.metering.openai;

import java.util.ArrayList;
import java.util.List;

public final class MalformedKey {

    private static final String FIRST_WORD = "orchard";
    private static final String SECOND_WORD = "lantern";

    private MalformedKey() {
    }

    public static String with(int character) {
        return FIRST_WORD + (char) character + SECOND_WORD;
    }

    public static String plain() {
        return FIRST_WORD + SECOND_WORD;
    }

    public static List<String> partsFoundIn(String text) {
        List<String> found = new ArrayList<>();
        if (text.contains(FIRST_WORD)) {
            found.add("first word");
        }
        if (text.contains(SECOND_WORD)) {
            found.add("second word");
        }
        return found;
    }
}
