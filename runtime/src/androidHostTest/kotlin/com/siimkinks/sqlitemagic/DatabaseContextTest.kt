package com.siimkinks.sqlitemagic

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP
import android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
import android.content.res.AssetManager
import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.migration.MigrationResource
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import java.io.File
import java.io.FileNotFoundException

internal class DatabaseContextTest {
  @Test
  fun `the application provides the path of the database`() {
    val application = mock<Application> {
      on { getDatabasePath("test.db") } doReturn File("/databases/test.db")
    }

    val path = application
      .environment()
      .databasePath("test.db")

    assertThat(path).isEqualTo("/databases/test.db")
  }

  @Test
  fun `the assets of the application provide the migration scripts`() {
    val assets = mock<AssetManager> {
      on { open("2.sql") } doReturn "CREATE TABLE a (id);\nDROP TABLE b;".byteInputStream()
      on { open("feature2.sql") } doThrow FileNotFoundException()
    }
    val application = mock<Application> {
      on { getAssets() } doReturn assets
    }
    val scripts = listOf("2.sql", "feature2.sql").map { name ->
      val resource = MigrationResource(
        name = name,
        required = false,
        allowEmpty = false
      )
      application
        .environment()
        .migrationScripts()
        .open(resource)
        ?.lines
        ?.toList()
    }

    assertThat(scripts)
      .containsExactly(listOf("CREATE TABLE a (id);", "DROP TABLE b;"), null)
      .inOrder()
  }

  @Test
  fun `the flags of the application select the debug migrations`() {
    val debuggable = listOf(FLAG_ALLOW_BACKUP or FLAG_DEBUGGABLE, FLAG_ALLOW_BACKUP).map { flags ->
      val info = ApplicationInfo().also { it.flags = flags }
      mock<Application> { on { applicationInfo } doReturn info }
        .environment()
        .isDebuggable
    }

    assertThat(debuggable)
      .containsExactly(true, false)
      .inOrder()
  }
}
