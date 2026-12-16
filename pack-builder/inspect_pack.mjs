import { DatabaseSync } from 'node:sqlite';

for (const file of ['math_pack.sqlite', 'tamil_pack.sqlite']) {
  const db = new DatabaseSync(file, { readOnly: true });
  console.log(`\n================ ${file} ================`);
  for (const t of ['chunks', 'chunks_fts', 'chunk_vec', 'glossary', 'meta']) {
    const n = db.prepare(`SELECT COUNT(*) AS n FROM ${t}`).get().n;
    console.log(`${t}: ${n}`);
  }
  console.table(db.prepare('SELECT * FROM meta').all());
  db.close();
}
