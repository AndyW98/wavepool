package app.stillwater.ai.agent

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.browser.BrowserCapability
import app.stillwater.ai.browser.SiteRules
import app.stillwater.ai.data.AiApprovalEntity
import app.stillwater.ai.data.AiDao
import app.stillwater.ai.data.AiSiteRuleEntity
import app.stillwater.ai.data.AiTier

class AiApprovals(private val dao: AiDao) {
    /**
     * For a [BrowserAction]: the site's rule in [sandboxId] (#25: site rules never apply in another sandbox), else
     * the capability's tier, else its default. Without a sandbox no site rule applies.
     */
    suspend fun tierFor(
        action: AiAction, argumentsJson: String = "{}", currentHost: String? = null, sandboxId: String? = null,
    ): AiTier {
        if (action !is BrowserAction) return dao.getApproval(action.id)?.tier ?: defaultTier(action)
        return siteTier(action, argumentsJson, currentHost, sandboxId) ?: capabilityTier(action.capability)
    }

    /** The host this call acts on, canonical; null when unknown, unusable or the lookup throws. */
    fun hostOf(action: BrowserAction, argumentsJson: String, currentHost: String?): String? =
        runCatching { action.hostFor(argumentsJson, currentHost) }.getOrNull()?.let(SiteRules::normalizeHost)

    private suspend fun siteTier(action: BrowserAction, argumentsJson: String, currentHost: String?, sandboxId: String?): AiTier? {
        val rules = dao.siteRules(sandboxId ?: return null)
        return SiteRules.resolve(rules, action.capability, hostOf(action, argumentsJson, currentHost))
    }

    /** The Browse tier for [host] in the sandbox [sandboxId], asked when the page leaves for another host. */
    suspend fun browseTier(sandboxId: String, host: String): AiTier {
        val default = capabilityTier(BrowserCapability.BROWSE)
        if (default == AiTier.NEVER) return default
        return SiteRules.resolve(dao.siteRules(sandboxId), BrowserCapability.BROWSE, host) ?: default
    }

    /**
     * #26: whether the sandbox [sandboxId] has a Browse site exception of Allow for [host] (the owner chose "Always allow on
     * this site"), so a Network of "Ask each time" doesn't ask before the browser goes there.
     */
    suspend fun siteAllowsBrowse(sandboxId: String, host: String): Boolean =
        SiteRules.resolve(dao.siteRules(sandboxId), BrowserCapability.BROWSE, host) == AiTier.ALLOW

    suspend fun capabilityTier(capability: BrowserCapability): AiTier =
        dao.getApproval(capability.id)?.tier ?: capability.defaultTier

    suspend fun setCapabilityTier(capability: BrowserCapability, tier: AiTier) =
        dao.setApproval(AiApprovalEntity(capability.id, tier))

    /** "Always allow on this site": a rule in the chat's sandbox [sandboxId] only. */
    suspend fun allowOnSite(sandboxId: String, capability: BrowserCapability, host: String) =
        dao.setSiteRule(AiSiteRuleEntity(host, capability.id, AiTier.ALLOW, sandboxId))

    suspend fun alwaysAllow(actionId: String) = dao.setApproval(AiApprovalEntity(actionId, AiTier.ALLOW))

    companion object {
        fun defaultTier(action: AiAction): AiTier = if (action.readOnly) AiTier.ALLOW else AiTier.ASK
    }
}
