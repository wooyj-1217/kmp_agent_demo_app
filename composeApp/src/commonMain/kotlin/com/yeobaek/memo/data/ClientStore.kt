package com.yeobaek.memo.data

/** Updates publish only after durable storage succeeds. Failed writes must throw. */
interface ClientStore {
    suspend fun read(): ClientSnapshot
    suspend fun update(transform: (ClientSnapshot) -> ClientSnapshot): ClientSnapshot
}
