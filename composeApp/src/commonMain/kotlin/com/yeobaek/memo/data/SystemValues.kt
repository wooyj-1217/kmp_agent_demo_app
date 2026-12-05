package com.yeobaek.memo.data

import kotlin.time.Clock
import kotlin.uuid.Uuid

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
fun newOperationId(): String = Uuid.random().toString()

@OptIn(kotlin.time.ExperimentalTime::class)
fun currentTimestamp(): String = Clock.System.now().toString()
