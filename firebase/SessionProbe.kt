package cz.courierledger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import cz.courierledger.security.*
import cz.courierledger.training.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Copied into the isolated emulator job only. No account or network in the live project. */
class SessionProbe : ComponentActivity() {
    private val stage get() = requireNotNull(intent.getStringExtra("stage"))
    private val pin = "439152"
    private val email = "test-owner@example.test"
    private val password = "local-only-test-pass"
    private fun report(status: String) {
        File(filesDir,"$stage.status").writeText(status)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            try {
                check(FirebaseApp.getInstance().options.projectId=="demo-kurierx")
                val auth = FirebaseAuth.getInstance()
                auth.useEmulator("127.0.0.1",9099)
                FirebaseFirestore.getInstance().useEmulator("127.0.0.1",8080)
                val manager = LicenseManager(applicationContext)
                val marker = File(filesDir,"identity")
                manager.start()
                withTimeout(90000L) {
                    when(stage) {
                        "owner","trainer" -> {
                            manager.state.first { it is LicenseState.NeedsActivation }
                            check(auth.currentUser == null)
                            if (stage=="owner") {
                                manager.signInOwner(email,password)
                                manager.state.first { it==LicenseState.Owner }
                                check(auth.currentUser?.uid==KURIERX_OWNER_UID)
                            } else {
                                manager.activate("Eva","Model","A123","KX-ABCD-EFGH-JKLM")
                                manager.state.first { it is LicenseState.Active }
                                manager.trainer.first { it }
                                check(auth.currentUser?.isAnonymous==true)
                            }
                            marker.writeText(requireNotNull(auth.currentUser?.uid))
                            withContext(Dispatchers.IO) { PinManager(applicationContext).setPin(pin) }
                            manager.lock()
                            check(manager.locked.value && auth.currentUser?.uid==marker.readText())
                        }
                        "ownerReturn","trainerReturn" -> {
                            manager.state.first { it==LicenseState.Owner || it is LicenseState.Active }
                            check(manager.locked.value && auth.currentUser?.uid==marker.readText())
                            check(runCatching { manager.unlock("123456") }.isFailure && manager.locked.value)
                            manager.unlock(pin)
                            check(!manager.locked.value && auth.currentUser?.uid==marker.readText())
                            if (stage=="ownerReturn") {
                                manager.signOutOwner()
                                manager.state.first { it==LicenseState.OwnerSignIn }
                                check(auth.currentUser==null)
                            } else {
                                manager.trainer.first { it }
                                lessons(marker.readText())
                            }
                        }
                        "ownerLogin" -> {
                            manager.state.first { it==LicenseState.OwnerSignIn }
                            check(auth.currentUser==null)
                            manager.signInOwner(email,password)
                            manager.state.first { it==LicenseState.Owner }
                            check(auth.currentUser?.uid==marker.readText())
                        }
                        else -> error("unknown stage")
                    }
                }
                manager.stop()
                report("PASS")
            } catch (e:Throwable) { report("FAIL " + e.stackTraceToString().take(1800)) }
        }
    }

    private suspend fun lessons(uid: String) {
        val store = TrainingStore(applicationContext,uid)
        store.open()
        val first = store.add(SessionForm("Eva Model","Jan Test","2026-12-10","Liboc","REG","08:00","2"))
        suspend fun synced():Session {
            while(store.entries[first.id]?.pending!=false) delay(100)
            return store.entries.getValue(first.id)
        }
        suspend fun change(row:Session, form:SessionForm?, why:String):String? {
            val result=CompletableDeferred<String?>()
            store.change(row,form,why){ result.complete(it) }
            return result.await()
        }
        store.put(synced().begin())
        val test=synced()
        val questions=CzechExam.variant(requireNotNull(test.variant))
        store.put(test.copy(answers=questions.map { it.example }).submit())
        val completed=synced()
        check(completed.score==20)
        check(change(completed,null,"   ")!=null)
        val edited=completed.form.copy(rounds="5")
        check(change(completed,edited,"Два выезда") == null)
        val updated=synced()
        check(updated.rev==1L && updated.progress==20 && updated.form==edited && updated.score==20)
        check(change(updated,null,"Дубликат") == null)
        check(first.id !in store.entries)
        store.detach()
        val reopened=TrainingStore(applicationContext,uid)
        reopened.open()
        delay(700)
        check(first.id !in reopened.entries && !reopened.localError && !reopened.networkError)
        reopened.detach()
    }
}
