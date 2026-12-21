use rusqlite::Connection;

/// Execute a PRAGMA statement that returns results without consuming the rows.
fn set_pragma(conn: &Connection, sql: &str) -> rusqlite::Result<()> {
    let mut stmt = conn.prepare(sql)?;
    let _ = stmt.query([])?;
    Ok(())
}

/// Create all tables, FTS virtual table, triggers, and indexes.
pub fn create_all_tables(conn: &Connection) -> rusqlite::Result<()> {
    conn.execute_batch(
        "
        CREATE TABLE IF NOT EXISTS documents (
            id TEXT NOT NULL PRIMARY KEY,
            title TEXT NOT NULL,
            file_name TEXT NOT NULL,
            mime_type TEXT NOT NULL,
            file_path TEXT NOT NULL,
            file_size INTEGER NOT NULL,
            page_count INTEGER NOT NULL,
            author TEXT NOT NULL,
            description TEXT NOT NULL,
            thumbnail_path TEXT,
            imported_at INTEGER NOT NULL,
            last_opened_at INTEGER NOT NULL,
            modified_at INTEGER NOT NULL DEFAULT 0,
            is_favorite INTEGER NOT NULL DEFAULT 0,
            is_conflict INTEGER NOT NULL DEFAULT 0,
            conflict_with TEXT,
            collection_id TEXT,
            encryption_iv BLOB,
            text_content TEXT,
            barcode_format TEXT,
            barcode_value TEXT,
            current_page INTEGER NOT NULL DEFAULT 0,
            reading_position TEXT,
            content_hash TEXT
        );

        CREATE TABLE IF NOT EXISTS tags (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL UNIQUE,
            color INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS collections (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            icon TEXT NOT NULL,
            sort_order INTEGER NOT NULL,
            parent_id TEXT
        );

        CREATE TABLE IF NOT EXISTS document_tags (
            document_id TEXT NOT NULL,
            tag_id TEXT NOT NULL,
            PRIMARY KEY (document_id, tag_id),
            FOREIGN KEY (document_id) REFERENCES documents(id) ON DELETE CASCADE,
            FOREIGN KEY (tag_id) REFERENCES tags(id) ON DELETE CASCADE
        );

        CREATE VIRTUAL TABLE IF NOT EXISTS documents_fts USING fts5(
            title, author, description, text_content
        );

        CREATE INDEX IF NOT EXISTS idx_document_tags_document_id
            ON document_tags(document_id);
        CREATE INDEX IF NOT EXISTS idx_document_tags_tag_id
            ON document_tags(tag_id);

        ",
    )?;
    conn.execute_batch(FTS_TRIGGERS)?;
    // сбой перестройки индекса не мешает открыть хранилище: старый индекс остаётся, попытка — при следующем открытии
    if let Err(e) = keeper_fts_upgrade(conn) {
        if let Ok(mut last) = LAST_FTS_UPGRADE_ERROR.lock() {
            *last = Some(e.to_string());
        }
    }

    Ok(())
}

/// keeper: последняя ошибка перестройки индекса (приложение забирает её в свой журнал).
pub static LAST_FTS_UPGRADE_ERROR: std::sync::Mutex<Option<String>> = std::sync::Mutex::new(None);

/// keeper: база, созданная до 1.3, имеет триггеры FTS, индексирующие описание карточек целиком (с секретами).
/// При открытии они заменяются, а индекс переписывается без описаний карточек. Повторно — ничего не делает.
fn keeper_fts_upgrade(conn: &Connection) -> rusqlite::Result<()> {
    let sql: Option<String> = conn
        .query_row(
            "SELECT sql FROM sqlite_master WHERE type='trigger' AND name='fts_after_insert'",
            [],
            |r| r.get(0),
        )
        .ok();
    if sql.as_deref().map_or(true, |s| s.contains("x-keeper")) {
        return Ok(());
    }
    conn.execute_batch("SAVEPOINT keeper_fts")?;
    let r = conn
        .execute_batch(
            "DROP TRIGGER IF EXISTS fts_after_insert;
             DROP TRIGGER IF EXISTS fts_after_delete;
             DROP TRIGGER IF EXISTS fts_after_update;",
        )
        .and_then(|_| conn.execute_batch(FTS_TRIGGERS))
        .and_then(|_| {
            conn.execute_batch(
                "DELETE FROM documents_fts;
                 INSERT INTO documents_fts(rowid, title, author, description, text_content)
                 SELECT rowid, title, author,
                     CASE WHEN mime_type LIKE 'application/x-keeper-%' THEN '' ELSE description END,
                     text_content FROM documents;",
            )
        });
    match r {
        Ok(()) => conn.execute_batch("RELEASE keeper_fts"),
        Err(e) => {
            let _ = conn.execute_batch("ROLLBACK TO keeper_fts; RELEASE keeper_fts");
            Err(e)
        }
    }
}

/// keeper: описание карточек «Хранителя» (JSON полей, в том числе секретных `s.*` — CVV, PIN, пароли,
/// фразы восстановления) в полнотекстовый индекс не попадает. Поиск карточек идёт по text_content,
/// куда приложение пишет только несекретные поля.
const FTS_TRIGGERS: &str = concat!(
    "CREATE TRIGGER IF NOT EXISTS fts_after_insert AFTER INSERT ON documents BEGIN\n",
    "    INSERT INTO documents_fts(rowid, title, author, description, text_content)\n",
    "    VALUES (new.rowid, new.title, new.author,\n",
    "        CASE WHEN new.mime_type LIKE 'application/x-keeper-%' THEN '' ELSE new.description END,\n",
    "        new.text_content);\n",
    "END;\n",
    "CREATE TRIGGER IF NOT EXISTS fts_after_delete AFTER DELETE ON documents BEGIN\n",
    "    DELETE FROM documents_fts WHERE rowid = old.rowid;\n",
    "END;\n",
    "CREATE TRIGGER IF NOT EXISTS fts_after_update AFTER UPDATE OF title, author, description, text_content, mime_type ON documents BEGIN\n",
    "    DELETE FROM documents_fts WHERE rowid = old.rowid;\n",
    "    INSERT INTO documents_fts(rowid, title, author, description, text_content)\n",
    "    VALUES (new.rowid, new.title, new.author,\n",
    "        CASE WHEN new.mime_type LIKE 'application/x-keeper-%' THEN '' ELSE new.description END,\n",
    "        new.text_content);\n",
    "END;\n",
);

/// Schema version history:
///   0 — initial
///   1 — add `content_hash` column
///
/// The version written by [`create_all_tables`].
pub const CURRENT_SCHEMA_VERSION: i64 = 1;

/// Migrate the schema from an older version up to [`CURRENT_SCHEMA_VERSION`].
///
/// Runs in a single `BEGIN IMMEDIATE … COMMIT` transaction: either every step
/// commits, or the database is left exactly as it was. Idempotent — calling it
/// on an up-to-date database is a no-op.
pub fn migrate_schema(conn: &Connection) -> rusqlite::Result<()> {
    let from = get_schema_version(conn)?;
    if from >= CURRENT_SCHEMA_VERSION {
        return Ok(());
    }

    conn.execute_batch("BEGIN IMMEDIATE")?;
    match apply_migrations(conn, from) {
        Ok(()) => conn.execute_batch("COMMIT"),
        Err(e) => {
            let _ = conn.execute_batch("ROLLBACK");
            Err(e)
        }
    }
}

/// Apply each step from `from` up to the current version (inside a transaction).
fn apply_migrations(conn: &Connection, mut version: i64) -> rusqlite::Result<()> {
    while version < CURRENT_SCHEMA_VERSION {
        match version {
            // v0 -> v1: add `content_hash` to pre-existing databases.
            0 => {
                if !column_exists(conn, "documents", "content_hash")? {
                    conn.execute_batch("ALTER TABLE documents ADD COLUMN content_hash TEXT")?;
                }
            }
            other => {
                return Err(rusqlite::Error::InvalidParameterName(format!(
                    "no migration path from schema version {other} to {CURRENT_SCHEMA_VERSION}"
                )));
            }
        }
        version += 1;
        set_schema_version(conn, version)?;
    }
    Ok(())
}

/// True if `table` has a column named `column` (keeps migrations idempotent).
fn column_exists(conn: &Connection, table: &str, column: &str) -> rusqlite::Result<bool> {
    let mut stmt = conn.prepare(&format!("PRAGMA table_info({table})"))?;
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let name: String = row.get(1)?;
        if name == column {
            return Ok(true);
        }
    }
    Ok(false)
}

/// Open a SQLCipher-encrypted database.
/// Cipher settings are set BEFORE the key, as recommended by SQLCipher docs.
pub fn open_encrypted(path: &str, master_key: &[u8]) -> rusqlite::Result<Connection> {
    let hex_key = hex::encode(master_key);
    let conn = Connection::open(path)?;
    set_pragma(&conn, "PRAGMA cipher_compatibility = 4")?;
    set_pragma(&conn, "PRAGMA cipher_kdf_algorithm = sha512")?;
    set_pragma(&conn, "PRAGMA cipher_hmac_algorithm = sha512")?;
    set_pragma(&conn, "PRAGMA kdf_iter = 256000")?;
    set_pragma(&conn, "PRAGMA cipher_page_size = 4096")?;
    set_pragma(&conn, "PRAGMA cipher_default_kdf_iter = 256000")?;
    set_pragma(&conn, &format!("PRAGMA key = \"x'{hex_key}'\""))?;
    // Verify the key
    conn.query_row("SELECT count(*) FROM sqlite_master", [], |_| Ok(()))?;
    Ok(conn)
}

pub fn open_plain(path: &str) -> rusqlite::Result<Connection> {
    Connection::open(path)
}

pub fn get_schema_version(conn: &Connection) -> rusqlite::Result<i64> {
    conn.query_row("PRAGMA user_version", [], |row| row.get(0))
}

pub fn set_schema_version(conn: &Connection, version: i64) -> rusqlite::Result<()> {
    conn.execute_batch(&format!("PRAGMA user_version = {version}"))
}

/// Open an encrypted DB and create all tables in one call.
/// Creates parent directories if they don't exist.
pub fn create_encrypted_db(path: &str, master_key: &[u8]) -> rusqlite::Result<Connection> {
    if let Some(parent) = std::path::Path::new(path).parent() {
        std::fs::create_dir_all(parent)
            .map_err(|e| rusqlite::Error::ToSqlConversionFailure(Box::new(e)))?;
    }
    let conn = open_encrypted(path, master_key)?;
    create_all_tables(&conn)?;
    Ok(conn)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// keeper: секретные поля карточек (в описании) не находятся полнотекстовым поиском — и в новой базе,
    /// и в базе со старыми триггерами после открытия; описание обычных документов ищется как раньше.
    #[test]
    fn keeper_card_descriptions_not_in_fts() {
        fn ins(conn: &Connection, id: &str, mime: &str, desc: &str) {
            conn.execute(
                "INSERT INTO documents (id, title, file_name, mime_type, file_path, file_size, page_count, author, description, imported_at, last_opened_at)
                 VALUES (?1, 't', 'f', ?2, '', 0, 0, '', ?3, 0, 0)",
                rusqlite::params![id, mime, desc],
            )
            .unwrap();
        }
        fn hits(conn: &Connection, q: &str) -> i64 {
            conn.query_row("SELECT count(*) FROM documents_fts WHERE documents_fts MATCH ?1", [q], |r| r.get(0)).unwrap()
        }
        // старая база: прежние триггеры индексируют описание целиком
        let conn = Connection::open_in_memory().unwrap();
        create_all_tables(&conn).unwrap();
        conn.execute_batch(
            "DROP TRIGGER fts_after_insert;
             CREATE TRIGGER fts_after_insert AFTER INSERT ON documents BEGIN
                 INSERT INTO documents_fts(rowid, title, author, description, text_content)
                 VALUES (new.rowid, new.title, new.author, new.description, new.text_content);
             END;",
        )
        .unwrap();
        ins(&conn, "c1", "application/x-keeper-card", "{\"f\":{\"s.cvv\":\"zzsecret\"}}");
        ins(&conn, "d1", "application/pdf", "ordinarydesc");
        assert_eq!(hits(&conn, "zzsecret"), 1, "старый триггер индексирует секрет");
        create_all_tables(&conn).unwrap(); // открытие базы новой версией
        assert_eq!(hits(&conn, "zzsecret"), 0);
        assert_eq!(hits(&conn, "ordinarydesc"), 1);
        // новые карточки и правки — тоже без описания
        ins(&conn, "c2", "application/x-keeper-card", "{\"f\":{\"s.pin\":\"qqsecret\"}}");
        conn.execute("UPDATE documents SET description = 'yysecret' WHERE id = 'c1'", []).unwrap();
        assert_eq!(hits(&conn, "qqsecret") + hits(&conn, "yysecret"), 0);
        create_all_tables(&conn).unwrap(); // повторно — без изменений
        assert_eq!(hits(&conn, "ordinarydesc"), 1);
    }

    #[test]
    fn test_create_all_tables_plain_db() {
        let conn = Connection::open_in_memory().unwrap();
        create_all_tables(&conn).unwrap();

        let tables: Vec<String> = conn
            .prepare("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")
            .unwrap()
            .query_map([], |row| row.get(0))
            .unwrap()
            .filter_map(|r| r.ok())
            .collect();
        assert!(tables.contains(&"documents".into()));
        assert!(tables.contains(&"tags".into()));
        assert!(tables.contains(&"collections".into()));
        assert!(tables.contains(&"document_tags".into()));

        let fts_exists: bool = conn
            .prepare("SELECT 1 FROM sqlite_master WHERE type='table' AND name='documents_fts'")
            .unwrap()
            .exists([])
            .unwrap();
        assert!(fts_exists);
    }

    #[test]
    fn test_open_encrypted_in_memory() {
        let master_key = (0..32).collect::<Vec<u8>>();
        let conn = Connection::open_in_memory().unwrap();
        let hex_key = hex::encode(&master_key);
        set_pragma(&conn, "PRAGMA cipher_compatibility = 4").unwrap();
        set_pragma(&conn, &format!("PRAGMA key = \"x'{hex_key}'\"")).unwrap();
        conn.execute("CREATE TABLE t (id INTEGER)", []).unwrap();
        conn.execute("INSERT INTO t VALUES (42)", []).unwrap();
        let val: i32 = conn
            .query_row("SELECT id FROM t", [], |row| row.get(0))
            .unwrap();
        assert_eq!(val, 42);
    }

    #[test]
    fn test_encrypted_db_file_roundtrip() {
        let master_key = (0..32).collect::<Vec<u8>>();
        let tmp = tempfile::NamedTempFile::new().unwrap();
        let path = tmp.path().to_str().unwrap().to_string();

        {
            let conn = open_encrypted(&path, &master_key).unwrap();
            create_all_tables(&conn).unwrap();
            conn.execute(
                "INSERT INTO documents (id, title, file_name, mime_type, file_path, file_size, page_count, author, description, imported_at, last_opened_at, modified_at, is_favorite, is_conflict, current_page) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15)",
                rusqlite::params!["doc1", "Test Doc", "test.txt", "text/plain", "files/test.txt", 100i64, 1, "Author", "Desc", 1000i64, 1000i64, 1000i64, 0, 0, 0],
            ).unwrap();
        }

        {
            let conn = open_encrypted(&path, &master_key).unwrap();
            let title: String = conn
                .query_row(
                    "SELECT title FROM documents WHERE id = ?1",
                    ["doc1"],
                    |row| row.get(0),
                )
                .unwrap();
            assert_eq!(title, "Test Doc");
        }
    }

    #[test]
    fn test_wrong_key_fails() {
        let master_key = (0..32).collect::<Vec<u8>>();
        let wrong_key = (1..33).collect::<Vec<u8>>();
        let tmp = tempfile::NamedTempFile::new().unwrap();
        let path = tmp.path().to_str().unwrap().to_string();

        {
            let conn = open_encrypted(&path, &master_key).unwrap();
            create_all_tables(&conn).unwrap();
        }

        {
            let result = open_encrypted(&path, &wrong_key);
            assert!(result.is_err());
        }
    }

    #[test]
    fn test_migrate_schema_adds_content_hash_and_is_idempotent() {
        let conn = Connection::open_in_memory().unwrap();
        // Minimal v0 schema: `documents` without content_hash, user_version 0.
        conn.execute_batch(
            "CREATE TABLE documents (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL);
             INSERT INTO documents (id, title) VALUES ('d1', 'Doc');",
        )
        .unwrap();
        assert_eq!(get_schema_version(&conn).unwrap(), 0);
        assert!(!column_exists(&conn, "documents", "content_hash").unwrap());

        migrate_schema(&conn).unwrap();

        assert_eq!(get_schema_version(&conn).unwrap(), CURRENT_SCHEMA_VERSION);
        assert!(column_exists(&conn, "documents", "content_hash").unwrap());
        let title: String = conn
            .query_row("SELECT title FROM documents WHERE id = 'd1'", [], |r| {
                r.get(0)
            })
            .unwrap();
        assert_eq!(title, "Doc", "migration must preserve existing rows");

        // Idempotent: re-running is a no-op, not a recursion.
        migrate_schema(&conn).unwrap();
        assert_eq!(get_schema_version(&conn).unwrap(), CURRENT_SCHEMA_VERSION);
    }

    #[test]
    fn test_migrate_schema_noop_on_current_db() {
        let conn = Connection::open_in_memory().unwrap();
        create_all_tables(&conn).unwrap();
        set_schema_version(&conn, CURRENT_SCHEMA_VERSION).unwrap();

        migrate_schema(&conn).unwrap();

        assert_eq!(get_schema_version(&conn).unwrap(), CURRENT_SCHEMA_VERSION);
        assert!(column_exists(&conn, "documents", "content_hash").unwrap());
    }
}
