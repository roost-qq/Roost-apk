package io.github.roostqq.mobile

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WizardChecksTest {
    private val account = Account("1234567", "fixture-bot-secret")
    private val model = Model(key = "fixture-model-secret")
    private fun checked() = Draft(null).apply {
        account = this@WizardChecksTest.account
        model = this@WizardChecksTest.model
        tested(qq = true, passed = true)
        tested(qq = false, passed = true)
    }.toConfig()

    private fun reload(config: Config) = Config.decode(JSONObject(config.encode().toString()))

    @Test fun olderSettingsAreUsableWithoutInventingSuccessfulTests() {
        val old = checked().encode().apply { remove("checks") }
        val loaded = Config.decode(old)
        assertEquals(CheckState.UNTESTED, loaded.accountState)
        assertEquals(CheckState.UNTESTED, loaded.modelState)
        assertNull(Draft(loaded).verified)
        assertTrue(loaded.setupReminders().isEmpty())
        val draft = Draft(loaded, 1)
        draft.model = model.copy(key = "different")
        assertEquals(CheckState.CHANGED, draft.modelState)
        assertEquals(listOf(1), reload(draft.toConfig()).setupReminders().map { it.step })
    }

    @Test fun retainedChecksAreLocalAndDoNotStoreSecretCopies() {
        val config = checked()
        val saved = reload(config)
        assertEquals(config, saved)
        assertEquals(account, Draft(saved).verified)
        assertEquals(CheckState.PASSED, saved.modelState)
        assertTrue(saved.setupReminders().isEmpty())
        val receipts = saved.checks.encode().toString() + saved.checks.toString()
        assertFalse(receipts.contains(account.secret))
        assertFalse(receipts.contains(model.key))
    }

    @Test fun failedRetestOverridesPreviousSuccessEvenWhenLeavingWithoutSaving() {
        val saved = checked()
        val draft = Draft(saved, 1)
        assertTrue(saved.recordCheck(false, draft.tested(qq = false, passed = false)))
        assertEquals(CheckState.FAILED, draft.modelState)
        val restored = reload(saved)
        assertEquals(CheckState.FAILED, restored.modelState)
        assertEquals(listOf(1), restored.setupReminders().map { it.step })
        val retry = Draft(restored, 1)
        assertTrue(restored.recordCheck(false, retry.tested(qq = false, passed = true)))
        assertTrue(reload(restored).setupReminders().isEmpty())
        assertTrue(restored.recordCheck(true, retry.tested(qq = true, passed = false)))
        assertNull(retry.verified)
        assertEquals(listOf(0), reload(restored).setupReminders().map { it.step })
    }

    @Test fun unsavedCredentialsCannotInvalidateActiveSettingsOrReusePasses() {
        val saved = checked()
        val draft = Draft(saved, 1)
        draft.model = model.copy(id = PRO)
        assertEquals(CheckState.CHANGED, draft.modelState)
        draft.model = model.copy(key = "replacement")
        assertEquals(CheckState.CHANGED, draft.modelState)
        assertFalse(saved.recordCheck(false, draft.tested(qq = false, passed = false)))
        draft.switchTo(Provider.COMPATIBLE)
        assertEquals(CheckState.CHANGED, draft.modelState)
        draft.switchTo(Provider.DEEPSEEK)
        assertEquals(CheckState.FAILED, draft.modelState)
        draft.account = account.copy(secret = "replacement")
        assertNull(draft.verified)
        assertFalse(saved.recordCheck(true, draft.tested(qq = true, passed = false)))
        assertTrue(reload(saved).setupReminders().isEmpty())
    }

    @Test fun onlyEffectiveConnectionChangesInvalidateTests() {
        val draft = Draft(checked(), 1)
        draft.model = model.copy(provider = Provider.COMPATIBLE, base = "https://host.example/v1/chat/completions")
        draft.tested(qq = false, passed = true)
        val saved = reload(draft.toConfig())
        assertEquals(CheckState.PASSED, saved.copy(model = saved.model.clean().copy(prompt = "新提示")).modelState)
        val changed = saved.copy(model = saved.model.copy(base = "https://other.example/v1"))
        assertEquals(CheckState.CHANGED, changed.modelState)
        assertEquals(listOf(1), changed.setupReminders().map { it.step })
        val local = Draft(changed, 1).apply { switchTo(Provider.FIXED) }.toConfig()
        assertEquals(CheckState.LOCAL, local.modelState)
        assertNull(local.checks.model)
        assertTrue(local.setupReminders().isEmpty())
    }

    @Test fun editingUnrelatedStepsPreservesFailuresAndRuleChanges() {
        val original = checked()
        val changed = original.copy(rules = original.rules.copy(groupAt = false))
        assertEquals(listOf(2), changed.setupReminders().map { it.step })
        val modelEdit = Draft(changed, 1)
        changed.recordCheck(false, modelEdit.tested(qq = false, passed = false))
        assertEquals(listOf(1, 2), reload(modelEdit.toConfig()).setupReminders().map { it.step })
        val confirmed = Draft(changed, 2).toConfig()
        assertEquals(listOf(1), reload(confirmed).setupReminders().map { it.step })
    }
}
