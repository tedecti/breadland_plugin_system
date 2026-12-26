package me.tedecti.phone;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Complaints of players. Like PhoneStore, it must only be used inside PhoneStore#run. */
class PhoneReportStore {
    enum Status {
        PENDING("На рассмотрении", 0xFFE8920C), RESOLVED("Решено", 0xFF2FA84F), REJECTED("Отклонено", 0xFFD8343F);

        final String title;
        final int color;

        Status(String title, int color) {
            this.title = title;
            this.color = color;
        }

        /** @return null if there is no such status: it comes from a client */
        static Status of(String name) {
            for (Status status : values()) if (status.name().equals(name)) return status;
            return null;
        }
    }

    /**
     * What a player fills in.
     *
     * @param target   the name of the offender as it was typed, may be empty
     * @param happened when, in the words of the player
     * @param place    where, the same
     * @param links    evidence outside of the phone
     * @param images   evidence from the gallery
     */
    record Form(String category, String target, String text, String happened, String place, String links, List<Long> images) {
        static final Form EMPTY = new Form("", "", "", "", "", "", List.of());
    }

    /** @param reply of the administration, may be empty. @param handler who has decided, null for nobody yet */
    record Report(long id, UUID author, String authorName, Form form, Status status, String reply, String handler, long at) {}

    private static final String SELECT = "SELECT r.*, a.name AS author_name, h.name AS handler_name FROM reports r"
        + " LEFT JOIN players a ON a.id = r.author LEFT JOIN players h ON h.id = r.handler";
    /** An administrator must not see or decide what is said about them. */
    private static final String NOT_ABOUT = " AND r.target <> ? COLLATE NOCASE";

    private final PhoneStore store;

    PhoneReportStore(PhoneStore store) {
        this.store = store;
    }

    private final PhoneStore.RowReader<Report> report = row -> new Report(row.getLong("id"), PhoneStore.uuid(row.getString("author")), row.getString("author_name"),
        new Form(row.getString("category"), row.getString("target"), row.getString("text"), row.getString("happened"), row.getString("place"), row.getString("links"), List.of()),
        Status.valueOf(row.getString("status")), row.getString("reply"), row.getString("handler_name"), row.getLong("created_at"));

    long add(UUID author, Form form, long now) throws SQLException {
        store.update("INSERT INTO reports (author, category, target, text, happened, place, links, status, reply, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, '', ?)",
            author, form.category(), form.target(), form.text(), form.happened(), form.place(), form.links(), Status.PENDING.name(), now);
        long id = store.lastId();
        for (long image : form.images()) store.update("INSERT OR IGNORE INTO report_images VALUES (?, ?)", id, image);
        return id;
    }

    int countSince(UUID author, long since) throws SQLException {
        return store.first(row -> row.getInt(1), "SELECT COUNT(*) FROM reports WHERE author = ? AND created_at >= ?", author, since);
    }

    /** The latest first. */
    List<Report> of(UUID author, int limit, int offset) throws SQLException {
        return store.list(report, SELECT + " WHERE r.author = ? ORDER BY r.id DESC LIMIT ? OFFSET ?", author, limit, offset);
    }

    /** For an administrator. Those that wait are shown from the oldest, the others from the latest. */
    List<Report> with(Status status, String admin, int limit, int offset) throws SQLException {
        return store.list(report, SELECT + " WHERE r.status = ?" + NOT_ABOUT + " ORDER BY r.id " + (status == Status.PENDING ? "ASC" : "DESC") + " LIMIT ? OFFSET ?",
            status.name(), admin, limit, offset);
    }

    int count(Status status, String admin) throws SQLException {
        return store.first(row -> row.getInt(1), "SELECT COUNT(*) FROM reports r WHERE r.status = ?" + NOT_ABOUT, status.name(), admin);
    }

    /** With the photos. @param admin the name of an administrator, null for a player. @return null if they may not see it */
    Report get(long id, UUID viewer, String admin) throws SQLException {
        Report found = admin == null ? store.first(report, SELECT + " WHERE r.id = ? AND r.author = ?", id, viewer)
            : store.first(report, SELECT + " WHERE r.id = ? AND (r.author = ? OR r.target <> ? COLLATE NOCASE)", id, viewer, admin);
        if (found == null) return null;
        List<Long> images = store.list(row -> row.getLong(1), "SELECT image FROM report_images WHERE report = ? ORDER BY rowid", id);
        Form form = found.form();
        return new Report(id, found.author(), found.authorName(), new Form(form.category(), form.target(), form.text(), form.happened(), form.place(), form.links(), images),
            found.status(), found.reply(), found.handler(), found.at());
    }

    void setStatus(long id, Status status, UUID handler) throws SQLException {
        store.update("UPDATE reports SET status = ?, handler = ? WHERE id = ?", status.name(), handler, id);
    }

    void setReply(long id, String reply, UUID handler) throws SQLException {
        store.update("UPDATE reports SET reply = ?, handler = ? WHERE id = ?", reply, handler, id);
    }
}
