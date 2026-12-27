package moe.shizuku.manager.ext.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Counts the changes of something that runs, which is what wakes the extensions that follow it. */
class Changes {
    private val _count = MutableStateFlow(0)
    val count: StateFlow<Int> = _count.asStateFlow()

    /** After the change, so that whoever it wakes finds it. */
    fun mark() = _count.update { it + 1 }
}

/** What `kiri.follow` waits on. Once [isOver], nothing changes any more. */
class Followed(val changes: Changes, val isOver: () -> Boolean)
