package com.lamboorg.mail.contacts

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Service
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SyncResult
import android.os.Bundle
import android.os.IBinder
import android.provider.ContactsContract
import com.lamboorg.mail.data.AccountKind
import com.lamboorg.mail.graph
import kotlinx.coroutines.runBlocking

/** The account Android shows under Settings › Accounts; it exists only to own synced contacts. */
class AuthenticatorService : Service() {
    private val authenticator by lazy { Stub(this) }
    override fun onBind(intent: Intent?): IBinder = authenticator.iBinder

    private class Stub(ctx: Context) : AbstractAccountAuthenticator(ctx) {
        override fun editProperties(r: AccountAuthenticatorResponse?, t: String?): Bundle? = null
        override fun addAccount(r: AccountAuthenticatorResponse?, t: String?, a: String?, f: Array<out String>?, o: Bundle?): Bundle? = null
        override fun confirmCredentials(r: AccountAuthenticatorResponse?, a: Account?, o: Bundle?): Bundle? = null
        override fun getAuthToken(r: AccountAuthenticatorResponse?, a: Account?, t: String?, o: Bundle?): Bundle? = null
        override fun getAuthTokenLabel(t: String?): String? = null
        override fun updateCredentials(r: AccountAuthenticatorResponse?, a: Account?, t: String?, o: Bundle?): Bundle? = null
        override fun hasFeatures(r: AccountAuthenticatorResponse?, a: Account?, f: Array<out String>?): Bundle? = null
    }
}

class ContactsSyncService : Service() {
    private val adapter by lazy { Adapter(applicationContext) }
    override fun onBind(intent: Intent?): IBinder = adapter.syncAdapterBinder

    private class Adapter(ctx: Context) : AbstractThreadedSyncAdapter(ctx, true) {
        override fun onPerformSync(account: Account, extras: Bundle?, authority: String?, provider: ContentProviderClient, syncResult: SyncResult) {
            val g = context.graph
            runBlocking {
                val acc = g.db.accounts().all().firstOrNull { it.kind == AccountKind.PROTON && it.email.equals(account.name, true) }
                if (acc == null) {
                    syncResult.stats.numAuthExceptions++
                    return@runBlocking
                }
                try {
                    val pm = g.repo.proton(acc.id)
                    val r = ContactsSync(pm.api, pm.keyring, account, provider).run()
                    syncResult.stats.numInserts += r.pulled.toLong()
                    syncResult.stats.numUpdates += r.pushed.toLong()
                    syncResult.stats.numDeletes += r.deleted.toLong()
                    g.prefs.putString("contactsSync_${acc.id}", "${System.currentTimeMillis()}|ok|${r.pulled}|${r.pushed}")
                    runCatching { g.repo.syncContacts(acc) }
                } catch (e: Exception) {
                    syncResult.stats.numIoExceptions++
                    g.prefs.putString("contactsSync_${acc.id}", "${System.currentTimeMillis()}|${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }
}

/** Turning phone contacts sync on and off for a Proton account. */
object PhoneContacts {
    private fun account(email: String) = Account(email, ContactsSync.ACCOUNT_TYPE)

    fun isOn(ctx: Context, email: String): Boolean =
        AccountManager.get(ctx).getAccountsByType(ContactsSync.ACCOUNT_TYPE).any { it.name.equals(email, true) }

    fun enable(ctx: Context, email: String) {
        val a = account(email)
        val am = AccountManager.get(ctx)
        if (am.getAccountsByType(ContactsSync.ACCOUNT_TYPE).none { it.name == email }) am.addAccountExplicitly(a, null, null)
        ContentResolver.setIsSyncable(a, ContactsContract.AUTHORITY, 1)
        ContentResolver.setSyncAutomatically(a, ContactsContract.AUTHORITY, true)
        ContentResolver.addPeriodicSync(a, ContactsContract.AUTHORITY, Bundle.EMPTY, 3 * 3600L)
        syncNow(email)
    }

    fun disable(ctx: Context, email: String) {
        val am = AccountManager.get(ctx)
        am.getAccountsByType(ContactsSync.ACCOUNT_TYPE).filter { it.name.equals(email, true) }.forEach {
            am.removeAccountExplicitly(it) // also removes the synced copies from the phone
        }
    }

    fun syncNow(email: String) {
        ContentResolver.requestSync(account(email), ContactsContract.AUTHORITY, Bundle().apply {
            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        })
    }
}
