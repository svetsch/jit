package jit.update;

import java.util.ArrayList;
import java.util.List;

/** A release version such as {@code 1.2.3} or {@code 1.2.3-SNAPSHOT}; a pre-release sorts before its release. */
public record Version(List<Integer> numbers, String qualifier) implements Comparable<Version> {

    /** Parses {@code v1.2.3}, {@code 1.2}, {@code 1.2.3-rc1}; returns {@code null} for anything else. */
    public static Version parse(String text) {
        if (text == null) {
            return null;
        }
        String t = text.strip();
        if (t.startsWith("v") || t.startsWith("V")) {
            t = t.substring(1);
        }
        int dash = t.indexOf('-');
        String core = dash < 0 ? t : t.substring(0, dash);
        String qualifier = dash < 0 ? "" : t.substring(dash + 1);
        if (!core.matches("\\d+(\\.\\d+)*")) {
            return null;
        }
        List<Integer> n = new ArrayList<>();
        for (String p : core.split("\\.")) {
            n.add(Integer.parseInt(p));
        }
        return new Version(List.copyOf(n), qualifier);
    }

    public boolean isPreRelease() {
        return !qualifier.isEmpty();
    }

    @Override
    public int compareTo(Version o) {
        int len = Math.max(numbers.size(), o.numbers.size());
        for (int k = 0; k < len; k++) {
            int a = k < numbers.size() ? numbers.get(k) : 0;
            int b = k < o.numbers.size() ? o.numbers.get(k) : 0;
            if (a != b) {
                return Integer.compare(a, b);
            }
        }
        if (isPreRelease() != o.isPreRelease()) {
            return isPreRelease() ? -1 : 1;
        }
        return qualifier.compareTo(o.qualifier);
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < numbers.size(); k++) {
            if (k > 0) {
                b.append('.');
            }
            b.append(numbers.get(k));
        }
        return qualifier.isEmpty() ? b.toString() : b + "-" + qualifier;
    }
}
