package me.tedecti.phone;

import java.util.Set;

/**
 * What others can tell from the side about someone with a phone: which app is open, and nothing of what is in it. The word is
 * written on the phone in the hand, and the client mod draws a picture for it.
 */
final class PhoneActivity {
    static final String CALL = "call", VIDEO = "video";
    /** Something, but not what: whoever is complained about may be standing next to them. */
    static final String OTHER = "other";

    private static final Set<String> CHATS = Set.of("chat", "newchat", "compose", "newgroup", "group", "groupadd", "member", "leaving", "requests", "attach", "shot");
    private static final Set<String> CONTACTS = Set.of("addcontact", "online", "contact");
    private static final Set<String> PHOTOS = Set.of("photo", "deleting", "share");
    private static final Set<String> BLOG = Set.of("post", "dropping", "comments", "newcomment", "newpost", "feed", "sharepost");

    private PhoneActivity() {}

    /**
     * Whether others may see the screen itself, and not only which app it is. Never a chat, nor what has pieces of chats in it: the
     * locked phone with its notifications, complaints, and the lists of chats to send something to. The mod checks the same.
     */
    static boolean isShown(String screen) {
        String name = screen.split("/")[0], activity = of(screen);
        return !activity.equals("messages") && !activity.equals(OTHER) && !name.equals(PhoneManager.LOCK) && !name.startsWith("share");
    }

    /** @param screen the path of an open screen */
    static String of(String screen) {
        String[] path = screen.split("/");
        String name = path[0];
        if (name.equals("app")) return path.length < 2 || PhoneApp.byId(path[1]) == null || path[1].equals(PhoneApp.REPORTS.getId()) ? OTHER : path[1];
        if (name.startsWith("chess")) return "chess";
        if (name.startsWith("uno")) return "uno";
        if (name.startsWith("note")) return "notes";
        if (PhoneCalls.handles(screen)) return CALL;
        if (CHATS.contains(name)) return "messages";
        if (CONTACTS.contains(name)) return "contacts";
        if (PHOTOS.contains(name)) return "photos";
        if (BLOG.contains(name)) return "blog";
        return switch (name) {
            case PhoneManager.LOCK, PhoneManager.HOME, "clips", "sudoku", "wordle", "music" -> name;
            case "newcall" -> "calls";
            default -> OTHER;
        };
    }
}
