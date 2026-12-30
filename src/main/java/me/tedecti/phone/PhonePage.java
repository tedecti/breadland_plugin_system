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
     * @param pin    what the pin at the side does, null for no pin
     * @param pinned whether the row is held at the top
     */
    record Row(UUID head, String title, String subtitle, String side, int unread, Boolean online, String action, String pin, boolean pinned) {
        Row(UUID head, String title, String subtitle, String side, int unread, Boolean online, String action) {
            this(head, title, subtitle, side, unread, online, action, null, false);
        }
    }

    /** One of a few parts of an app, named in a strip under the title. */
    record Tab(String label, String action, boolean chosen) {}

    /** @param browser whether this server allows the browser */
    record HomePage(boolean browser) implements PhonePage {}

    /** @param ringtone and sound the names of what is chosen */
    record SettingsPage(String ringtone, String sound) implements PhonePage {}

    /** An app that lives in the mod and needs nothing from the server: the clock, the calculator, games for one. */
    record LocalPage(String app) implements PhonePage {}

    /** A note being written. The mod sends the text by itself while it is typed, without waiting for an answer. */
    record NotePage(String back, String text, int maxLength, String save, String delete) implements PhonePage {}

    /**
     * A game of chess.
     *
     * @param board    64 letters from a8 to h1: PNBRQK are white, the small ones are black, a dot is an empty square
     * @param moves    what the player may do now, like "e2e4 e7e8q", empty when it is not their turn
     * @param last     the last move, empty at the beginning
     * @param check    the square of the king in check, -1 for none
     * @param black    the player is black, and the board is turned
     * @param opponent null for the bot
     * @param move     what to do with a move, which is added to the end
     */
    record ChessPage(String title, String back, String board, String moves, String last, int check, boolean black, UUID opponent, String name,
                     String note, String move, List<Button> buttons) implements PhonePage {}

    /** @param id null for a bot. @param cards how many are left */
    record UnoPlayer(UUID id, String name, int cards, boolean turn) {}

    /** @param code see Uno. @param playable whether it can be put down now */
    record UnoCard(int code, boolean playable) {}

    /**
     * A table of Uno. A tap on a card sends "unoplay/code/color".
     *
     * @param top     the card on the table
     * @param color   that must be followed, 0-3
     * @param others  the other players in the order of the table
     * @param reverse the order goes the other way
     * @param draw    what the deck does, null if nothing. @param pass the same for the button after a card is drawn
     * @param call    the button "Uno!", null if there is no need for it
     */
    record UnoPage(String back, String note, int top, int color, boolean reverse, boolean myTurn, List<UnoPlayer> others, List<UnoCard> hand,
                   String draw, String pass, String call, List<Button> buttons) implements PhonePage {}

    /** An app that is not ready yet. */
    record SoonPage(String app, String title) implements PhonePage {}

    /** The viewfinder: the mod takes the photo itself and sends it here. */
    record CameraPage() implements PhonePage {}

    /** The lock screen: the latest unread chats. */
    record LockPage(List<Row> notifications) implements PhonePage {}

    /** @param plus where the "+" in the corner leads */
    record ListPage(String title, String back, String plus, List<Row> rows, String note, List<Button> buttons, String previous, String next, List<Tab> tabs)
        implements PhonePage {
        ListPage(String title, String back, String plus, List<Row> rows, String note, List<Button> buttons, String previous, String next) {
            this(title, back, plus, rows, note, buttons, previous, next, List.of());
        }
    }

    /**
     * A post or a video sent to a chat.
     *
     * @param author null if it is not there any more
     * @param text   the beginning of its text
     * @param action opens it, null if it is not there any more
     */
    record Share(UUID author, String name, String text, boolean video, String action) {}

    /**
     * @param sender null for what the phone itself says, like "Bob has joined"
     * @param time   shown above the message; null if it came soon after the previous one
     * @param status shown below our own message: whether it has been read; null for nothing
     * @param action what a tap on the message does
     * @param share  a post in the message, null if there is none
     * @param id     its number, 0 if nobody can react to it
     * @param secret the text that only the mods of the two can read, null if it is not locked
     * @param voice  null if there is none
     */
    record Line(UUID sender, String name, String text, String time, long image, String action, String status, Share share, long id, List<Reaction> reactions, byte[] secret, Voice voice) {
        Line(UUID sender, String name, String text, String time, long image, String action, String status, Share share, long id, List<Reaction> reactions, byte[] secret) {
            this(sender, name, text, time, image, action, status, share, id, reactions, secret, null);
        }
    }

    /** A voice message. @param size of its file, 0 if it is gone */
    record Voice(long id, int size) {}

    /** @param kind one of {@link PhoneReactionStore}; a comment has only the first one, a heart */
    record Reaction(int kind, int count, boolean mine) {}

    /**
     * Who a chat is with, for its header.
     *
     * @param head   null for a group
     * @param online null if it does not matter here
     * @param call   what the button with a handset does, null for no button
     * @param video  the same for the button with a camera
     * @param own    the open key that others get for this player, null if there is none
     * @param key    that of the other one
     */
    record Header(UUID head, Boolean online, String call, String video, byte[] own, byte[] key) {}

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
     * @param react     where a reaction leads: the number of the message is added, and in a chat also the kind; null if one may not react
     * @param question  shown with the buttons in place of the text field, for a chat that has not been accepted yet; null for nothing
     * @param voiceSeconds how long a voice message may be, 0 if they cannot be sent here
     */
    record ChatPage(String title, String back, String details, String send, String hint, int maxLength, String attach, boolean names,
                    List<Line> lines, String older, Header header, String react, String question, List<Button> buttons, int voiceSeconds) implements PhonePage {}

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
     * @param back     where the arrow in the corner leads
     * @param plus     where the "+" in the corner leads
     * @param contact  writes to the author of an offer, null for no button
     * @param tabs     the parts of the blog, none for videos
     */
    record PostPage(Entry post, Entry previous, Entry next, String up, String down, String back, String plus, String contact, List<Tab> tabs) implements PhonePage {}

    /** @param play what a tap does. @param delete where the bin leads */
    record Song(long id, String title, int seconds, String play, String delete) {}

    /**
     * B.Music. What is played now goes to the mod apart from the screen, see ModProtocol#music.
     *
     * @param refusal why the app does not work for this player; null if it does
     * @param plus    where the "+" in the corner leads
     * @param volume  how loud the music of the player is for everyone, in percent
     */
    record MusicPage(String refusal, String plus, String note, List<Song> songs, int volume) implements PhonePage {}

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
        static final int TEXT = 0, HEADING = 1, NOTICE = 2, FIELD = 3, CARD = 4, BUTTON = 5, DANGER = 6, PHOTOS = 7, APP = 8;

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

        /** A card with a picture at the left. @param icon the name of the picture in the mod */
        static Block app(String icon, String title, String text, String mark, String action, int color) {
            return new Block(APP, title, text, icon, action, mark, null, color, List.of());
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
