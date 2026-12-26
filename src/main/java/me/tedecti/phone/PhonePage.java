package me.tedecti.phone;

import java.util.List;
import java.util.UUID;

/**
 * What a screen of the phone shows, without saying how: the client mod draws it on the phone in the hand.
 * Actions are click paths, see PhoneSocial; null means "nothing here". Photos are numbers of images, 0 is none.
 */
public sealed interface PhonePage {
    /** @param destructive drawn in red */
    record Button(String label, String action, boolean destructive) {}

    /**
     * @param head   whose head to show; null for a group
     * @param unread shown as a red badge if above zero
     * @param online null if it does not matter here
     */
    record Row(UUID head, String title, String subtitle, String side, int unread, Boolean online, String action) {}

    record HomePage() implements PhonePage {}

    record SettingsPage() implements PhonePage {}

    /** An app that is not ready yet. */
    record SoonPage(String app, String title) implements PhonePage {}

    /** The viewfinder: the mod takes the photo itself and sends it here. */
    record CameraPage() implements PhonePage {}

    /** The lock screen: the latest unread chats. */
    record LockPage(List<Row> notifications) implements PhonePage {}

    /** @param plus where the "+" in the corner leads */
    record ListPage(String title, String back, String plus, List<Row> rows, String note, List<Button> buttons, String previous, String next)
        implements PhonePage {}

    /**
     * @param sender null for what the phone itself says, like "Bob has joined"
     * @param time   shown above the message; null if it came soon after the previous one
     * @param status shown below our own message: whether it has been read; null for nothing
     * @param action what a tap on the message does
     */
    record Line(UUID sender, String name, String text, String time, long image, String action, String status) {}

    /**
     * Who a chat is with, for its header.
     *
     * @param head   null for a group
     * @param online null if it does not matter here
     * @param call   what the button with a handset does, null for no button
     * @param video  the same for the button with a camera
     */
    record Header(UUID head, Boolean online, String call, String video) {}

    /**
     * A chat, or comments to a post.
     *
     * @param details   where the title leads
     * @param send      what to do with a typed text
     * @param hint      what the empty text field says
     * @param attach    where the button for photos leads
     * @param names     show who has written each message
     * @param lines     from old to new
     * @param older     leads to the same chat with more messages, null if these are all
     * @param header    null if this is not a chat: then there is only the title
     */
    record ChatPage(String title, String back, String details, String send, String hint, int maxLength, String attach, boolean names,
                    List<Line> lines, String older, Header header) implements PhonePage {}

    record Thumbnail(long image, String action) {}

    record GridPage(String title, String back, String plus, List<Thumbnail> photos, String note, String previous, String next) implements PhonePage {}

    /** One photo with up to four buttons below. */
    record PhotoPage(String title, String back, long image, String note, List<Button> buttons, String previous, String next) implements PhonePage {}

    /**
     * One post of the blog. @param time ready to be shown. @param canDelete whether to show the button for it.
     * @param label why it is in the feed, null for nothing
     */
    record Entry(PhoneMediaStore.Post post, String time, boolean canDelete, String label) {}

    /**
     * A post in the feed, with its neighbours: the mod shows them while the post is swiped away.
     *
     * @param previous the post above, null at the top of the feed
     * @param next     the post below, null at its end
     * @param up       where a swipe down leads: the post above, or the feed made anew; null for nowhere
     * @param down     where a swipe up leads, null for nowhere
     */
    record PostPage(Entry post, Entry previous, Entry next, String up, String down) implements PhonePage {}

    /** @param play what a tap does. @param delete where the bin leads */
    record Song(long id, String title, int seconds, String play, String delete) {}

    /**
     * B.Music. What is played now goes to the mod apart from the screen, see ModProtocol#music.
     *
     * @param refusal why the app does not work for this player; null if it does
     * @param plus    where the "+" in the corner leads
     */
    record MusicPage(String refusal, String plus, String note, List<Song> songs) implements PhonePage {}

    /** Choosing a file for B.Music: the mod shows the files of the player. @param left how many more can be added today */
    record UploadPage(String title, String back, String note, int left, int maxBytes, int maxSeconds) implements PhonePage {}

    /**
     * Uploading a video: the mod shows the files of the player, cuts and packs the chosen one, and sends it.
     *
     * @param refusal   why this player cannot upload; null if they can
     * @param left      how many more can be added today
     * @param maxLength of the text under the video
     */
    record ClipUploadPage(String refusal, String back, String note, int left, int maxBytes, int maxSeconds, int maxHeight, int maxLength) implements PhonePage {}

    /**
     * One part of a {@link DocumentPage}.
     *
     * @param kind        what it looks like, the same numbers in the mod
     * @param hint        shown instead of an empty text
     * @param extra       a small sign at the side: what a second button does, or a mark like a status
     * @param extraAction null if it is only a mark
     * @param color       of the mark, 0 for the usual one
     */
    record Block(int kind, String label, String text, String hint, String action, String extra, String extraAction, int color, List<Thumbnail> photos) {
        static final int TEXT = 0, HEADING = 1, NOTICE = 2, FIELD = 3, CARD = 4, BUTTON = 5, DANGER = 6, PHOTOS = 7;

        static Block text(String text) {
            return new Block(TEXT, null, text, null, null, null, null, 0, List.of());
        }

        static Block heading(String text) {
            return new Block(HEADING, null, text, null, null, null, null, 0, List.of());
        }

        /** What has just happened, or what is wrong. */
        static Block notice(String text) {
            return new Block(NOTICE, null, text, null, null, null, null, 0, List.of());
        }

        static Block field(String label, String text, String hint, String action, String extra, String extraAction) {
            return new Block(FIELD, label, text, hint, action, extra, extraAction, 0, List.of());
        }

        static Block value(String label, String text) {
            return field(label, text, "", null, null, null);
        }

        static Block card(String title, String text, String mark, String action, int color) {
            return new Block(CARD, title, text, null, action, mark, null, color, List.of());
        }

        static Block button(String label, String action) {
            return new Block(BUTTON, label, null, null, action, null, null, 0, List.of());
        }

        static Block danger(String label, String action) {
            return new Block(DANGER, label, null, null, action, null, null, 0, List.of());
        }

        static Block photos(String label, List<Thumbnail> photos) {
            return new Block(PHOTOS, label, null, null, null, null, null, 0, photos);
        }
    }

    /** A long page of different parts. @param corner a word in the upper corner, null for nothing. @param cornerAction where it leads */
    record DocumentPage(String title, String back, String corner, String cornerAction, List<Block> blocks) implements PhonePage {
        DocumentPage(String title, String back, String corner, List<Block> blocks) {
            this(title, back, corner, null, blocks);
        }
    }

    /** @param text what is wrong, usually. @param submit what to do with a typed text */
    record InputPage(String title, String text, String label, int maxLength, String initial, String submitLabel, String submit, String back)
        implements PhonePage {}
}
