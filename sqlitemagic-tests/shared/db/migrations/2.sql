ALTER TABLE "book" ADD COLUMN "status" TEXT NOT NULL DEFAULT 'DRAFT'
CREATE TABLE IF NOT EXISTS "book_log" ("id" INTEGER PRIMARY KEY AUTOINCREMENT, "book_id" INTEGER NOT NULL DEFAULT 0, "title" TEXT NOT NULL DEFAULT '', "score" REAL NOT NULL DEFAULT 0.0)
CREATE VIRTUAL TABLE IF NOT EXISTS main."book_fts" USING fts5("title", content='book', content_rowid='id', tokenize='porter unicode61')
CREATE TRIGGER IF NOT EXISTS main."book_fts_ai" AFTER INSERT ON "book" BEGIN INSERT INTO "book_fts"(rowid, "title") VALUES (new."id", new."title"); END
CREATE TRIGGER IF NOT EXISTS main."book_fts_ad" AFTER DELETE ON "book" BEGIN INSERT INTO "book_fts"("book_fts", rowid, "title") VALUES ('delete', old."id", old."title"); END
CREATE TRIGGER IF NOT EXISTS main."book_fts_au" AFTER UPDATE OF "id", "title", rowid, oid, _rowid_ ON "book" WHEN old."id" IS NOT new."id" OR old."title" IS NOT new."title" BEGIN INSERT INTO "book_fts"("book_fts", rowid, "title") VALUES ('delete', old."id", old."title"); INSERT INTO "book_fts"(rowid, "title") VALUES (new."id", new."title"); END
INSERT INTO main."book_fts"("book_fts") VALUES ('rebuild')
