package com.iqsocial.iq_message.data.local

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * What a store from an older version is put through when it is opened.
 *
 * There is no SQLite on the JVM these run on, so this looks at what is asked of it: one
 * column added, with a value for the rows already there, and nothing else touched.
 */
class ChatStoreMigrationTest {

    private fun statementsOf(migrate: (SQLiteConnection) -> Unit): List<String> {
        val asked = mutableListOf<String>()
        val statement = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SQLiteStatement::class.java)
        ) { _, method, _ -> if (method.name == "step") false else null } as SQLiteStatement
        migrate(object : SQLiteConnection {
            override fun prepare(sql: String): SQLiteStatement {
                asked += sql
                return statement
            }

            override fun close() = Unit
        })
        return asked
    }

    @Test
    fun `5 to 6 only adds a column, and every row there keeps its sound`() {
        val step = ChatStore.ADD_UPLOAD_MUTE
        assertEquals(5 to 6, step.startVersion to step.endVersion)
        assertEquals(
            listOf("ALTER TABLE `uploads` ADD COLUMN `muteAudio` INTEGER NOT NULL DEFAULT 0"),
            statementsOf { step.migrate(it) }
        )
    }

    @Test
    fun `a row says nothing about sound unless it is told to`() {
        val row = UploadRow(
            clientId = "a", conversationId = "b", path = "", thumbPath = "", body = "", size = 0L,
            kind = "video", aspect = 1f, hd = false, durationMs = 0L, waveform = "[]",
            replyToId = "", createdAt = 0L
        )
        assertFalse(row.muteAudio)
    }
}
