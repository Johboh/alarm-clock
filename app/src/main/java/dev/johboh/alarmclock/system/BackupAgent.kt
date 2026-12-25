package dev.johboh.alarmclock.system

import android.content.Context
import android.os.ParcelFileDescriptor
import android.app.backup.BackupAgent as AndroidBackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import java.io.File

/**
 * Android copies the files that are named in res/xml/backup_rules.xml and data_extraction_rules.xml. This only
 * remembers that they came back, so that the app knows its alarms are from another time, or another phone.
 */
class BackupAgent : AndroidBackupAgent() {
    override fun onRestoreFinished() {
        restored(createDeviceProtectedStorageContext()).createNewFile()
    }

    // For backups of single values, which this app doesn't make.
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) = Unit
    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) = Unit

    companion object {
        /** Exists after a restore, until the alarms were set again. [context] is the device-protected one. */
        fun restored(context: Context) = File(context.noBackupFilesDir, "restored")
    }
}
