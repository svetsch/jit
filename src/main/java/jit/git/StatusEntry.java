package jit.git;

/**
 * One line of {@code git status --porcelain}.
 *
 * @param x index status
 * @param y work tree status
 */
public record StatusEntry(String path, String origPath, char x, char y) {

    public boolean isUntracked() {
        return x == '?';
    }

    public boolean isConflict() {
        return x == 'U' || y == 'U' || (x == 'A' && y == 'A') || (x == 'D' && y == 'D');
    }

    public boolean hasStaged() {
        return !isConflict() && x != ' ' && x != '?' && x != '!';
    }

    public boolean hasUnstaged() {
        return isConflict() || isUntracked() || y != ' ';
    }

    /** Status letter for the unstaged list. */
    public char unstagedStatus() {
        if (isConflict()) {
            return 'U';
        }
        return isUntracked() ? 'A' : y;
    }

    /** How git describes a conflict ("both modified", "deleted by them", …), or {@code null}. */
    public String conflictKind() {
        return switch ("" + x + y) {
            case "UU" -> "both modified";
            case "AA" -> "both added";
            case "DD" -> "both deleted";
            case "AU" -> "added by us";
            case "UA" -> "added by them";
            case "DU" -> "deleted by us";
            case "UD" -> "deleted by them";
            default -> null;
        };
    }

    public char stagedStatus() {
        return x;
    }
}
