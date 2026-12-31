package org.viptv.app

import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession

internal object LineupReviewStore : RemoteSessionStore {
    override suspend fun read(): SavedRemoteSession? = null
    override suspend fun save(session: SavedRemoteSession) = Unit
    override suspend fun clear() = Unit
}

internal const val ReviewPath = "/api/iptv/live/lineups/gaps"
internal const val Blue = """{"id":"blue_1","source":"Blue","stream":"Harbour News HD","evidence":"name","listing_now":true}"""
internal const val Green = """{"id":"green-2","source":"Green","stream":"HBR News","evidence":"alias","listing_now":false}"""
internal const val Harbour = """{"number":214,"name":"Harbour News","category":"Local","conflict":false,"choices":[$Blue,$Green]}"""
internal const val Orchard = """{"number":215,"name":"Orchard Sport","category":"Sport","conflict":true,"choices":[]}"""
internal const val Lantern = """{"number":216,"name":"Lantern","category":"Drama","conflict":false,"choices":[]}"""

internal fun gapsJson(vararg groups: String) =
    """{"lineup_id":"US_Combined","revision":"snapshot_1","gaps":[${groups.joinToString(",")}]}"""
