use std::sync::{Arc, Mutex};

// ---------------------------------------------------------------------------
// DbHandle — managed SQLCipher connection
// ---------------------------------------------------------------------------

/// Atomically-held vault state. On `lock()` the connection is closed and the
/// master key zeroized, satisfying the invariant "a locked vault has no usable
/// DB encryption key and no open encrypted connection".
struct DbState {
    conn: Option<rusqlite::Connection>,
    encryption_key: Option<crate::crypto::secrets::MasterKey>,
}

#[derive(uniffi::Object)]
pub struct DbHandle {
    inner: Arc<Mutex<DbState>>,
}

#[uniffi::export]
impl DbHandle {
    #[uniffi::constructor]
    pub fn open_encrypted(path: String, master_key: Vec<u8>) -> Result<Self, crate::error::Error> {
        let conn = crate::db::schema::open_encrypted(&path, &master_key)?;
        Ok(Self {
            inner: Arc::new(Mutex::new(DbState {
                conn: Some(conn),
                encryption_key: Some(crate::crypto::secrets::MasterKey(master_key)),
            })),
        })
    }

    #[uniffi::constructor]
    pub fn open_plain(path: String) -> Result<Self, crate::error::Error> {
        let conn = crate::db::schema::open_plain(&path)?;
        Ok(Self {
            inner: Arc::new(Mutex::new(DbState {
                conn: Some(conn),
                encryption_key: None,
            })),
        })
    }

    #[uniffi::constructor]
    pub fn create_encrypted(
        path: String,
        master_key: Vec<u8>,
    ) -> Result<Self, crate::error::Error> {
        let conn = crate::db::schema::create_encrypted_db(&path, &master_key)?;
        Ok(Self {
            inner: Arc::new(Mutex::new(DbState {
                conn: Some(conn),
                encryption_key: Some(crate::crypto::secrets::MasterKey(master_key)),
            })),
        })
    }

    /// Lock the vault: close the SQLCipher connection and zeroize the master
    /// key. Idempotent — safe to call on an already-locked handle.
    pub fn lock(&self) -> Result<(), crate::error::Error> {
        let mut state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        if let Some(conn) = state.conn.take() {
            let _ = conn.close();
        }
        if let Some(mut key) = state.encryption_key.take() {
            use zeroize::Zeroize;
            key.zeroize();
        }
        Ok(())
    }

    pub fn is_locked(&self) -> bool {
        self.inner.lock().map(|s| s.conn.is_none()).unwrap_or(true)
    }

    pub fn list_documents(
        &self,
    ) -> Result<Vec<crate::db::queries::DocumentRow>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::list_documents(conn)?)
    }

    pub fn get_document(
        &self,
        id: String,
    ) -> Result<Option<crate::db::queries::DocumentRow>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::get_document(conn, &id)?)
    }

    pub fn find_document_by_hash(
        &self,
        hash: String,
    ) -> Result<Option<crate::db::queries::DocumentRow>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::find_document_by_hash(conn, &hash)?)
    }

    pub fn add_document(
        &self,
        doc: crate::db::queries::DocumentRow,
    ) -> Result<(), crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::add_document(conn, &doc)?)
    }

    pub fn delete_document(&self, id: String) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::delete_document(conn, &id)?)
    }

    pub fn update_document(
        &self,
        id: String,
        title: String,
        is_favorite: bool,
    ) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::update_document(
            conn,
            &id,
            &title,
            is_favorite,
        )?)
    }

    pub fn update_document_title(
        &self,
        id: String,
        new_title: String,
    ) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        let existing = crate::db::queries::get_document(conn, &id)?
            .ok_or_else(|| crate::error::Error::Database(format!("Document {} not found", id)))?;
        Ok(crate::db::queries::update_document(
            conn,
            &id,
            &new_title,
            existing.is_favorite,
        )?)
    }

    pub fn add_document_full(
        &self,
        doc: crate::db::queries::DocumentRow,
        text_content: Option<String>,
    ) -> Result<(), crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::add_document_full(
            conn,
            &doc,
            text_content.as_deref(),
        )?)
    }

    pub fn list_collections(
        &self,
    ) -> Result<Vec<crate::db::queries::CollectionRow>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::list_collections(conn)?)
    }

    pub fn list_tags(&self) -> Result<Vec<crate::db::queries::TagRow>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::list_tags(conn)?)
    }

    /// Backfill/extend a document's indexed text after import. The FTS trigger
    /// re-indexes text_content so later searches pick up the content.
    pub fn update_document_text_content(
        &self,
        id: String,
        text_content: Option<String>,
    ) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::update_document_text_content(
            conn,
            &id,
            text_content.as_deref(),
        )?)
    }

    pub fn search_documents(
        &self,
        query: String,
    ) -> Result<Vec<crate::db::fts::FtsResult>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::fts::search(conn, &query)?)
    }

    pub fn search_documents_with_snippet(
        &self,
        query: String,
    ) -> Result<Vec<crate::db::fts::FtsSnippetResult>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::fts::search_with_snippet(conn, &query)?)
    }

    pub fn search_documents_with_all_matches(
        &self,
        query: String,
    ) -> Result<Vec<crate::db::fts::MultiMatchResult>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        let results = crate::db::fts::search_with_all_matches(conn, &query)?;
        Ok(results
            .into_iter()
            .map(|r| {
                let page_matches = crate::db::fts::extract_page_matches(&r.highlighted);
                crate::db::fts::MultiMatchResult {
                    rank: r.rank,
                    id: r.id,
                    title: r.title,
                    first_snippet: r.snippet,
                    additional_matches: page_matches,
                }
            })
            .collect())
    }

    pub fn search_in_document(
        &self,
        document_id: String,
        query: String,
    ) -> Result<Vec<crate::db::fts::FtsSnippetResult>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::fts::search_in_document(
            conn,
            &document_id,
            &query,
        )?)
    }

    pub fn rebuild_fts_index(&self) -> Result<(), crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::fts::rebuild_index(conn)?)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn import_document(
        &self,
        base_dir: String,
        id: String,
        title: String,
        file_data: Vec<u8>,
        mime_type: String,
        author: String,
        description: String,
        text_content: Option<String>,
    ) -> Result<String, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        let base = std::path::Path::new(&base_dir);
        Ok(crate::db::storage::import_document(
            conn,
            base,
            &id,
            &title,
            &file_data,
            &mime_type,
            &author,
            &description,
            text_content.as_deref(),
            state.encryption_key.as_ref().map(|k| k.as_slice()),
        )?)
    }

    /// keeper: импорт файла по пути — содержимое читается здесь, в памяти ядра, а не в куче JVM
    /// (большой PDF или фото не вызывает OutOfMemoryError в приложении). Буфер затирается после записи.
    #[allow(clippy::too_many_arguments)]
    pub fn import_document_from_file(
        &self,
        base_dir: String,
        id: String,
        title: String,
        path: String,
        mime_type: String,
        author: String,
        description: String,
        text_content: Option<String>,
    ) -> Result<String, crate::error::Error> {
        let data = zeroize::Zeroizing::new(
            std::fs::read(&path).map_err(|e| crate::error::Error::Io(e.to_string()))?,
        );
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        let base = std::path::Path::new(&base_dir);
        Ok(crate::db::storage::import_document(
            conn,
            base,
            &id,
            &title,
            &data,
            &mime_type,
            &author,
            &description,
            text_content.as_deref(),
            state.encryption_key.as_ref().map(|k| k.as_slice()),
        )?)
    }

    pub fn export_document_file(
        &self,
        base_dir: String,
        id: String,
    ) -> Result<Option<Vec<u8>>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        let base = std::path::Path::new(&base_dir);
        Ok(crate::db::storage::export_document_file(
            conn,
            base,
            &id,
            state.encryption_key.as_ref().map(|k| k.as_slice()),
        ))
    }

    pub fn delete_document_full(
        &self,
        base_dir: String,
        id: String,
    ) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        let base = std::path::Path::new(&base_dir);
        Ok(crate::db::storage::delete_document_full(conn, base, &id)?)
    }

    pub fn merge_branch_a(
        &self,
        backup_db_path: String,
        backup_master_key: Vec<u8>,
        files: Vec<crate::types::KeyValue>,
        backup_key: Option<Vec<u8>>,
        local_key: Option<Vec<u8>>,
        files_dir: String,
    ) -> Result<crate::merge::MergeStats, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        crate::merge::branch_a_merge(
            &backup_db_path,
            &backup_master_key,
            conn,
            &files,
            backup_key.as_deref(),
            local_key.as_deref(),
            std::path::Path::new(&files_dir),
        )
    }

    /// Merge a backup into this open vault (Branch A), re-encrypting file blobs
    /// with the local master key. The backup is decrypted with its own password,
    /// so it may come from a vault with a different password.
    pub fn merge_backup(
        &self,
        base_dir: String,
        backup_data: Vec<u8>,
        backup_password: String,
    ) -> Result<crate::merge::MergeStats, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        crate::vault_ops::merge_backup_to_vault(
            std::path::Path::new(&base_dir),
            conn,
            state.encryption_key.as_ref().map(|k| k.as_slice()),
            &backup_data,
            &backup_password,
        )
    }

    /// keeper: снять копию хранилища прямо в файл. Под замком handle — ни одна запись в базу или
    /// в каталог файлов не идёт одновременно, поэтому копия согласована (база и файлы одного момента).
    /// Результат пишется во временный файл и переименовывается — без копий в памяти JVM.
    pub fn export_backup_file(
        &self,
        encryption_dir: String,
        database_dir: String,
        files_dir: String,
        vault_password: String,
        out_path: String,
    ) -> Result<u64, crate::error::Error> {
        let data = {
            let state = self
                .inner
                .lock()
                .map_err(|e| crate::error::Error::Database(e.to_string()))?;
            state
                .conn
                .as_ref()
                .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
            crate::vault_ops::export_vault_dirs(
                std::path::Path::new(&encryption_dir),
                std::path::Path::new(&database_dir),
                std::path::Path::new(&files_dir),
                &vault_password,
            )?
        };
        write_file_atomic(std::path::Path::new(&out_path), &data)?;
        Ok(data.len() as u64)
    }

    /// keeper: слить копию из файла (без передачи содержимого через JVM).
    pub fn merge_backup_file(
        &self,
        base_dir: String,
        backup_path: String,
        backup_password: String,
    ) -> Result<crate::merge::MergeStats, crate::error::Error> {
        let data = std::fs::read(&backup_path)?;
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        crate::vault_ops::merge_backup_to_vault(
            std::path::Path::new(&base_dir),
            conn,
            state.encryption_key.as_ref().map(|k| k.as_slice()),
            &data,
            &backup_password,
        )
    }

    pub fn list_documents_filtered(
        &self,
        limit: i64,
        offset: i64,
        collection_id: Option<String>,
        favorite_only: bool,
        tag_id: Option<String>,
    ) -> Result<Vec<crate::db::queries::DocumentRow>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::list_documents_filtered(
            conn,
            limit,
            offset,
            collection_id.as_deref(),
            favorite_only,
            tag_id.as_deref(),
        )?)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn update_document_full(
        &self,
        id: String,
        title: String,
        author: String,
        description: String,
        collection_id: Option<String>,
        is_favorite: bool,
        is_conflict: bool,
        conflict_with: Option<String>,
        current_page: i32,
        reading_position: Option<String>,
    ) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::update_document_full(
            conn,
            &id,
            &title,
            &author,
            &description,
            collection_id.as_deref(),
            is_favorite,
            is_conflict,
            conflict_with.as_deref(),
            current_page,
            reading_position.as_deref(),
        )?)
    }

    pub fn set_reading_position(
        &self,
        id: String,
        position: String,
    ) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::set_reading_position(
            conn, &id, &position,
        )?)
    }

    pub fn set_current_page(&self, id: String, page: i32) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::set_current_page(conn, &id, page)?)
    }

    pub fn add_collection(
        &self,
        col: crate::db::queries::CollectionRow,
    ) -> Result<(), crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::add_collection(conn, &col)?)
    }

    pub fn get_collection(
        &self,
        id: String,
    ) -> Result<Option<crate::db::queries::CollectionRow>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::get_collection(conn, &id)?)
    }

    pub fn update_collection(
        &self,
        id: String,
        name: String,
        icon: String,
        sort_order: i32,
        parent_id: Option<String>,
    ) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::update_collection(
            conn,
            &id,
            &name,
            &icon,
            sort_order,
            parent_id.as_deref(),
        )?)
    }

    pub fn delete_collection(&self, id: String) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::delete_collection(conn, &id)?)
    }

    pub fn add_tag(&self, tag: crate::db::queries::TagRow) -> Result<(), crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::add_tag(conn, &tag)?)
    }

    pub fn update_tag(
        &self,
        id: String,
        name: String,
        color: i64,
    ) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::update_tag(conn, &id, &name, color)?)
    }

    pub fn delete_tag(&self, id: String) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::delete_tag(conn, &id)?)
    }

    pub fn link_document_tag(
        &self,
        document_id: String,
        tag_id: String,
    ) -> Result<(), crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::link_document_tag(
            conn,
            &document_id,
            &tag_id,
        )?)
    }

    pub fn unlink_document_tag(
        &self,
        document_id: String,
        tag_id: String,
    ) -> Result<bool, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::unlink_document_tag(
            conn,
            &document_id,
            &tag_id,
        )?)
    }

    pub fn get_tags_for_document(
        &self,
        document_id: String,
    ) -> Result<Vec<crate::db::queries::TagRow>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::get_tags_for_document(
            conn,
            &document_id,
        )?)
    }

    pub fn get_documents_for_tag(
        &self,
        tag_id: String,
    ) -> Result<Vec<crate::db::queries::DocumentRow>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::queries::get_documents_for_tag(conn, &tag_id)?)
    }

    pub fn store_thumbnail(
        &self,
        base_dir: String,
        id: String,
        data: Vec<u8>,
    ) -> Result<(), crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let key = state.encryption_key.as_ref().map(|k| k.as_slice());
        crate::db::storage::store_thumbnail(std::path::Path::new(&base_dir), &id, &data, key)?;
        drop(state);
        Ok(())
    }

    pub fn load_thumbnail(
        &self,
        base_dir: String,
        id: String,
    ) -> Result<Option<Vec<u8>>, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let key = state.encryption_key.as_ref().map(|k| k.as_slice());
        let result = crate::db::storage::load_thumbnail(std::path::Path::new(&base_dir), &id, key);
        drop(state);
        Ok(result)
    }

    pub fn generate_thumbnail_for_document(
        &self,
        base_dir: String,
        id: String,
    ) -> Result<bool, crate::error::Error> {
        let data = self.export_document_file(base_dir.clone(), id.clone())?;
        match data {
            Some(file_data) => {
                let thumb = {
                    let state = self
                        .inner
                        .lock()
                        .map_err(|e| crate::error::Error::Database(e.to_string()))?;
                    let conn = state
                        .conn
                        .as_ref()
                        .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
                    let doc = crate::db::queries::get_document(conn, &id)?.ok_or_else(|| {
                        crate::error::Error::Database("document not found".into())
                    })?;
                    let mime = doc.mime_type.clone();
                    drop(state);
                    let files_dir = std::path::Path::new(&base_dir).join("files");
                    crate::db::storage::generate_thumbnail_with_scratch(
                        &file_data,
                        &mime,
                        Some(&files_dir),
                    )
                };
                match thumb {
                    Some(thumb) => {
                        let result = {
                            let state = self
                                .inner
                                .lock()
                                .map_err(|e| crate::error::Error::Database(e.to_string()))?;
                            let key = state.encryption_key.as_ref().map(|k| k.as_slice());
                            crate::db::storage::store_thumbnail(
                                std::path::Path::new(&base_dir),
                                &id,
                                &thumb,
                                key,
                            )
                        };
                        result?;
                        Ok(true)
                    }
                    None => Ok(false),
                }
            }
            None => Ok(false),
        }
    }

    pub fn get_schema_version(&self) -> Result<i64, crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::schema::get_schema_version(conn)?)
    }

    pub fn set_schema_version(&self, version: i64) -> Result<(), crate::error::Error> {
        let state = self
            .inner
            .lock()
            .map_err(|e| crate::error::Error::Database(e.to_string()))?;
        let conn = state
            .conn
            .as_ref()
            .ok_or_else(|| crate::error::Error::Database("vault is locked".into()))?;
        Ok(crate::db::schema::set_schema_version(conn, version)?)
    }
}

impl Drop for DbHandle {
    fn drop(&mut self) {
        // Close the encrypted connection and zeroize the master key even if
        // the caller forgot to call lock() explicitly.
        let _ = self.lock();
    }
}

// ---------------------------------------------------------------------------
// Free functions — Crypto
// ---------------------------------------------------------------------------

/// keeper: ошибка перестройки полнотекстового индекса при открытии (хранилище всё равно открыто) — для журнала.
#[uniffi::export]
pub fn take_fts_upgrade_error() -> Option<String> {
    crate::db::schema::LAST_FTS_UPGRADE_ERROR.lock().ok().and_then(|mut e| e.take())
}

#[uniffi::export]
pub fn generate_salt() -> Vec<u8> {
    crate::crypto::argon2::generate_salt()
}

#[uniffi::export]
pub fn derive_key(
    password: String,
    salt: Vec<u8>,
    memory_cost: u32,
    iterations: u32,
    parallelism: u32,
) -> Result<Vec<u8>, crate::error::Error> {
    let params = crate::crypto::argon2::Argon2Params::new(memory_cost, iterations, parallelism, 32);
    crate::crypto::argon2::validate_kdf_params(
        &params,
        &crate::crypto::argon2::KdfPolicy::default(),
    )?;
    crate::crypto::argon2::derive_key(&password, &salt, &params)
        .ok_or(crate::error::Error::Kdf("key derivation failed".into()))
}

#[uniffi::export]
pub fn encrypt_bytes(
    data: Vec<u8>,
    key: Vec<u8>,
) -> Result<crate::types::EncryptedData, crate::error::Error> {
    crate::crypto::aes_gcm::encrypt_bytes(&data, &key)
        .map(|(iv, ciphertext)| crate::types::EncryptedData { iv, ciphertext })
        .ok_or(crate::error::Error::Crypto("encryption failed".into()))
}

#[uniffi::export]
pub fn decrypt_bytes(
    data: crate::types::EncryptedData,
    key: Vec<u8>,
) -> Result<Vec<u8>, crate::error::Error> {
    crate::crypto::aes_gcm::decrypt_bytes(&data.ciphertext, &key, &data.iv)
        .ok_or(crate::error::Error::Crypto("decryption failed".into()))
}

#[uniffi::export]
pub fn generate_master_key() -> Vec<u8> {
    crate::crypto::aes_kw::generate_master_key()
}

#[uniffi::export]
pub fn wrap_key(kek: Vec<u8>, plaintext: Vec<u8>) -> Result<Vec<u8>, crate::error::Error> {
    crate::crypto::aes_kw::wrap(&kek, &plaintext)
        .ok_or(crate::error::Error::Crypto("key wrap failed".into()))
}

#[uniffi::export]
pub fn unwrap_key(wrapped: Vec<u8>, kek: Vec<u8>) -> Result<Vec<u8>, crate::error::Error> {
    crate::crypto::aes_kw::unwrap(&wrapped, &kek)
        .ok_or(crate::error::Error::Crypto("key unwrap failed".into()))
}

#[uniffi::export]
pub fn generate_aes_key() -> Vec<u8> {
    crate::crypto::aes_gcm::generate_key()
}

// ---------------------------------------------------------------------------
// Free functions — KDF
// ---------------------------------------------------------------------------

#[uniffi::export]
pub fn verify_password(
    password: String,
    salt: Vec<u8>,
    wrapped_key: Vec<u8>,
    memory_cost: u32,
    iterations: u32,
    parallelism: u32,
) -> bool {
    let params = crate::crypto::argon2::Argon2Params::new(memory_cost, iterations, parallelism, 32);
    // A password can never be verified if its parameters would be rejected at
    // derivation time — refuse rather than spend CPU on hostile inputs.
    if crate::crypto::argon2::validate_kdf_params(
        &params,
        &crate::crypto::argon2::KdfPolicy::default(),
    )
    .is_err()
    {
        return false;
    }
    crate::kdf::verify_password(&password, &salt, &wrapped_key, &params)
}

#[uniffi::export]
pub fn derive_backup_master_key(
    wrapped_key: Vec<u8>,
    password: String,
    salt: Vec<u8>,
    memory_cost: u32,
    iterations: u32,
    parallelism: u32,
) -> Result<Vec<u8>, crate::error::Error> {
    let params = crate::crypto::argon2::Argon2Params::new(memory_cost, iterations, parallelism, 32);
    crate::crypto::argon2::validate_kdf_params(
        &params,
        &crate::crypto::argon2::KdfPolicy::default(),
    )?;
    crate::kdf::derive_backup_master_key(&wrapped_key, &password, &salt, &params)
}

// ---------------------------------------------------------------------------
// Free functions — Vault format
// ---------------------------------------------------------------------------

#[uniffi::export]
pub fn export_vault(
    files: Vec<crate::types::KeyValue>,
    db_file: Option<Vec<u8>>,
    vault_password: String,
    keys: Vec<crate::types::KeyValue>,
    kdf_params: crate::crypto::argon2::Argon2Params,
) -> Result<Vec<u8>, crate::error::Error> {
    let exported = crate::format::export::export(
        &files,
        db_file.as_deref(),
        &vault_password,
        &keys,
        &kdf_params,
    )?;

    Ok(exported.data)
}

#[uniffi::export]
pub fn import_vault(
    vault_data: Vec<u8>,
    vault_password: String,
) -> Result<crate::format::import::ImportedContents, crate::error::Error> {
    let default_params = crate::crypto::argon2::Argon2Params::default();
    crate::format::import::import(&vault_data, &vault_password, &default_params)
}

/// Export a vault from explicit key/database/files directories.
///
/// The same implementation the desktop GUI uses (`vault_ops::export_vault_dir`),
/// so Android backups are byte-for-byte the same format.
#[uniffi::export]
pub fn export_vault_dir(
    encryption_dir: String,
    database_dir: String,
    files_dir: String,
    vault_password: String,
) -> Result<Vec<u8>, crate::error::Error> {
    crate::vault_ops::export_vault_dirs(
        std::path::Path::new(&encryption_dir),
        std::path::Path::new(&database_dir),
        std::path::Path::new(&files_dir),
        &vault_password,
    )
}

/// Import a backup and restore it to explicit key/database/files directories.
///
/// The same implementation the desktop GUI uses (`vault_ops::restore_backup_to_dir`),
/// so Android restore matches the GUI import path exactly.
#[uniffi::export]
pub fn restore_backup_to_dir(
    backup_data: Vec<u8>,
    vault_password: String,
    encryption_dir: String,
    database_dir: String,
    files_dir: String,
) -> Result<(), crate::error::Error> {
    crate::vault_ops::restore_backup_to_dirs(
        &backup_data,
        &vault_password,
        std::path::Path::new(&encryption_dir),
        std::path::Path::new(&database_dir),
        std::path::Path::new(&files_dir),
    )
}

/// keeper: восстановить хранилище из файла копии (содержимое не проходит через JVM).
#[uniffi::export]
pub fn restore_backup_file_to_dir(
    backup_path: String,
    vault_password: String,
    encryption_dir: String,
    database_dir: String,
    files_dir: String,
) -> Result<(), crate::error::Error> {
    let data = std::fs::read(&backup_path)?;
    crate::vault_ops::restore_backup_to_dirs(
        &data,
        &vault_password,
        std::path::Path::new(&encryption_dir),
        std::path::Path::new(&database_dir),
        std::path::Path::new(&files_dir),
    )
}

/// Запись через временный файл рядом и переименование: читатель не увидит половину файла.
fn write_file_atomic(path: &std::path::Path, data: &[u8]) -> Result<(), crate::error::Error> {
    use std::io::Write;
    let tmp = path.with_extension("part");
    {
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(data)?;
        f.sync_all()?;
    }
    std::fs::rename(&tmp, path)?;
    Ok(())
}

#[uniffi::export]
pub fn create_vault_layout(dir: String, password: String) -> Result<Vec<u8>, crate::error::Error> {
    crate::format::export::create_vault_layout(std::path::Path::new(&dir), &password)
}

#[uniffi::export]
pub fn restore_to_layout(
    contents: crate::format::import::ImportedContents,
    db_data: Vec<u8>,
    encryption_dir: String,
    database_dir: String,
    files_dir: String,
) -> Result<(), crate::error::Error> {
    crate::merge::branch_b_fresh_install(
        &contents,
        "",
        &db_data,
        std::path::Path::new(&encryption_dir),
        std::path::Path::new(&database_dir),
        std::path::Path::new(&files_dir),
    )
}

#[uniffi::export]
pub fn branch_b_fresh_install(
    contents: crate::format::import::ImportedContents,
    password: String,
    db_data: Vec<u8>,
    encryption_dir: String,
    database_dir: String,
    files_dir: String,
) -> Result<(), crate::error::Error> {
    crate::merge::branch_b_fresh_install(
        &contents,
        &password,
        &db_data,
        std::path::Path::new(&encryption_dir),
        std::path::Path::new(&database_dir),
        std::path::Path::new(&files_dir),
    )
}

#[cfg(test)]
mod keeper_concurrency_tests {
    use super::DbHandle;
    use std::sync::Arc;

    /// keeper: импорт по пути файла даёт тот же документ, что и импорт байтов; несуществующий файл — ошибка, не паника.
    #[test]
    fn import_from_file_roundtrip() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db = tmp.path().join("databases/librecrate.db");
        std::fs::create_dir_all(db.parent().unwrap()).unwrap();
        let h = DbHandle::create_encrypted(db.to_string_lossy().into(), (0..32).collect()).unwrap();
        let base: String = tmp.path().to_string_lossy().into();
        let data: Vec<u8> = (0..300_000u32).map(|k| (k % 251) as u8).collect();
        let f = tmp.path().join("page.bin");
        std::fs::write(&f, &data).unwrap();
        let id = h.import_document_from_file(base.clone(), "f1".into(), "p".into(), f.to_string_lossy().into(),
            "application/pdf".into(), "".into(), "".into(), None).unwrap();
        assert_eq!(id, "f1");
        assert_eq!(h.export_document_file(base.clone(), id).unwrap().unwrap(), data);
        assert!(h.import_document_from_file(base, "f2".into(), "p".into(), "/нет/такого".into(),
            "image/jpeg".into(), "".into(), "".into(), None).is_err());
    }

    /// keeper (SIGSEGV при сохранении страниц): одновременные сохранения страниц, миниатюры и чтение списка
    /// из нескольких потоков на одном DbHandle — без порчи данных (каждая страница читается обратно целиком).
    #[test]
    fn concurrent_page_saves_on_one_handle() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db = tmp.path().join("databases/librecrate.db");
        std::fs::create_dir_all(db.parent().unwrap()).unwrap();
        let h = Arc::new(DbHandle::create_encrypted(db.to_string_lossy().into(), (0..32).collect()).unwrap());
        let base: String = tmp.path().to_string_lossy().into();
        let threads: Vec<_> = (0..4u8)
            .map(|t| {
                let h = h.clone();
                let base = base.clone();
                std::thread::Builder::new()
                    .stack_size(512 * 1024)
                    .spawn(move || {
                        for i in 0..15u8 {
                            let id = format!("p-{t}-{i}");
                            let data: Vec<u8> = (0..(40_000 + i as usize * 997)).map(|k| (k as u8) ^ t ^ i).collect();
                            h.import_document(base.clone(), id.clone(), "p".into(), data.clone(), "image/jpeg".into(), "".into(), "".into(), None).unwrap();
                            h.store_thumbnail(base.clone(), id.clone(), vec![0xff, 0xd8, t, i]).unwrap();
                            let _ = h.list_documents().unwrap();
                            assert_eq!(h.export_document_file(base.clone(), id.clone()).unwrap().unwrap(), data);
                            assert_eq!(h.load_thumbnail(base.clone(), id).unwrap().unwrap(), vec![0xff, 0xd8, t, i]);
                        }
                    })
                    .unwrap()
            })
            .collect();
        for t in threads {
            t.join().unwrap();
        }
        assert_eq!(h.list_documents().unwrap().len(), 60);
    }
}
