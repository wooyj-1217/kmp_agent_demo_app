/* SQLDelight worker protocol, with SQLite images committed atomically to IndexedDB. */
importScripts("sql-wasm.js");

let sqlite;
let sqlModule;
let storage;
let inTransaction = false;
const ready = (async () => {
  sqlModule = await initSqlJs({ locateFile: name => new URL(name, self.location.href).href });
  storage = await new Promise((resolve, reject) => {
    const request = indexedDB.open("yeobaek.memo.sqlite", 1);
    request.onupgradeneeded = () => request.result.createObjectStore("images");
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(new Error("IndexedDB could not be opened"));
    request.onblocked = () => reject(new Error("IndexedDB upgrade is blocked"));
  });
  await reloadImage();
})();

async function reloadImage() {
  if (inTransaction) throw new Error("Cannot reload during a transaction");
  const record = await new Promise((resolve, reject) => {
    const transaction = storage.transaction("images", "readonly");
    const request = transaction.objectStore("images").get("sqlite");
    let result;
    request.onsuccess = () => { result = request.result; };
    transaction.oncomplete = () => resolve(result);
    transaction.onabort = transaction.onerror = () => reject(new Error("Saved SQLite image could not be read"));
  });
  const next = record ? new sqlModule.Database(new Uint8Array(record.bytes)) : new sqlModule.Database();
  try {
    next.run("PRAGMA foreign_keys=ON");
    const version = next.exec("PRAGMA user_version")[0].values[0][0];
    if (record && record.schemaVersion !== version) throw new Error("Saved SQLite schema metadata is inconsistent");
  } catch (error) { next.close(); throw error; }
  sqlite?.close();
  sqlite = next;
}

async function persist() {
  const image = sqlite.export();
  sqlite.run("PRAGMA foreign_keys=ON");
  const schemaVersion = sqlite.exec("PRAGMA user_version")[0].values[0][0];
  const bytes = image.buffer.slice(image.byteOffset, image.byteOffset + image.byteLength);
  await new Promise((resolve, reject) => {
    const transaction = storage.transaction("images", "readwrite");
    transaction.objectStore("images").put({ bytes, schemaVersion }, "sqlite");
    transaction.oncomplete = resolve;
    transaction.onabort = transaction.onerror = () => reject(new Error("SQLite image could not be committed"));
  });
}

async function handle(message) {
  const { id, action } = message;
  try {
    await ready;
    let results = [[0]];
    let columns = [];
    if (action === "begin_transaction") {
      sqlite.run("BEGIN TRANSACTION");
      inTransaction = true;
    } else if (action === "end_transaction") {
      sqlite.run("COMMIT");
      inTransaction = false;
      // A success response means the IndexedDB transaction is complete, not merely queued.
      await persist();
    } else if (action === "rollback_transaction") {
      sqlite.run("ROLLBACK");
      inTransaction = false;
    } else if (action === "exec") {
      const params = (message.params || []).map(value => typeof value === "boolean" ? (value ? 1 : 0) : value);
      for (const value of params) {
        if (typeof value === "number" && Number.isInteger(value) && !Number.isSafeInteger(value)) {
          throw new Error("Unsafe integer binding must not be persisted");
        }
      }
      const statement = sqlite.prepare(message.sql);
      let isQuery = false;
      results = [];
      try {
        columns = statement.getColumnNames();
        isQuery = columns.length > 0;
        statement.bind(params);
        while (statement.step()) {
          const row = statement.get();
          if (row.some(value => typeof value === "number" && Number.isInteger(value) && !Number.isSafeInteger(value))) {
            throw new Error("Unsafe integer result must not be reported");
          }
          results.push(row.map((value, index) => value !== null && ["deleted", "dirty", "attempted"].includes(columns[index]) ? value !== 0 : value));
        }
      } finally { statement.free(); }
      if (!isQuery) results = [[sqlite.getRowsModified()]];
      if (!inTransaction && /^\s*(INSERT|UPDATE|DELETE|REPLACE|CREATE|ALTER|DROP|PRAGMA\s+user_version\s*=)/i.test(message.sql)) await persist();
    } else throw new Error("Unsupported SQLite worker action");
    self.postMessage({ id, results: { columns, values: results } });
  } catch (_) {
    // Never include SQL, note content, parameters or credentials in diagnostics.
    self.postMessage({ id, error: "SQLite operation or durable image commit failed" });
  }
}

let queue = Promise.resolve();
self.onmessage = event => {
  if (event.data.action === "connect_control") {
    const port = event.data.port;
    port.onmessage = message => {
      queue = queue.then(async () => {
        try {
          await ready;
          if (message.data.action !== "reload") throw new Error("Unsupported control action");
          await reloadImage();
          port.postMessage({ id: message.data.id });
        } catch (_) { port.postMessage({ id: message.data.id, error: "Could not reload durable image" }); }
      });
    };
    port.start();
    return;
  }
  queue = queue.then(() => handle(event.data));
};
