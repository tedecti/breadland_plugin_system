package me.tedecti.phone;

/** Apps on the home screen, in the order they are shown (the icons on the item's screen follow it too). */
public enum PhoneApp {
    MESSAGES("messages", "Чаты", true),
    CALLS("calls", "Звонки", true),
    CONTACTS("contacts", "Контакты", true),
    CAMERA("camera", "Камера", true),
    PHOTOS("photos", "Фото", true),
    SETTINGS("settings", "Настройки", true),
    BLOG("blog", "Блог", true),
    CLIPS("clips", "TikTok", true),
    MUSIC("music", "Б.Музыка", true),
    REPORTS("reports", "Жалобы", true),
    NOTES("notes", "Заметки", true),
    CALCULATOR("calculator", "Кальк.", true),
    GAMES("games", "Игры", true),
    CLOCK("clock", "Часы", true),
    BROWSER("browser", "Браузер", true),
    STORE("store", "App Store", true);

    private final String id;
    private final String title;
    private final boolean ready;

    PhoneApp(String id, String title, boolean ready) {
        this.id = id;
        this.title = title;
        this.ready = ready;
    }

    public String getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    /** Apps that are not ready yet open a "coming soon" screen. */
    public boolean isReady() {
        return ready;
    }

    public static PhoneApp byId(String id) {
        for (PhoneApp app : values()) {
            if (app.id.equals(id)) return app;
        }
        return null;
    }
}
