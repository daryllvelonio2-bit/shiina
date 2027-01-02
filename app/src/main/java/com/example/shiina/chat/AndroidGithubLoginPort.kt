package com.example.shiina.chat

import android.content.Context
import com.example.shiina.core.cap.github.GithubBegin
import com.example.shiina.core.cap.github.GithubChallenge
import com.example.shiina.core.cap.github.GithubLoginPort
import com.example.shiina.core.model.oauth.DeviceGrant
import com.example.shiina.settings.AccountStore
import com.example.shiina.settings.PROVIDER_GITHUB
import com.example.shiina.settings.ProviderModelFactory

/**
 * App-side GitHub login port: device-code via [AccountStore], sealed on
 * device. The raw device grant lives only in memory inside [GithubBegin.grant]
 * until [finish] saves the session; chat cancellations save nothing.
 */
class AndroidGithubLoginPort(private val context: Context) : GithubLoginPort {

    override fun currentLogin(): String? =
        AccountStore.loadByProvider(context.applicationContext, PROVIDER_GITHUB)
            ?.takeIf { it.signedIn }
            ?.let { it.label.ifBlank { it.accountId }.ifBlank { null } }

    override suspend fun begin(): GithubBegin {
        val grant = AccountStore.beginGithubLogin(ProviderModelFactory.httpClient())
        val c = grant.challenge
        return GithubBegin(
            challenge = GithubChallenge(
                userCode = c.userCode,
                verificationUri = c.verificationUri,
                verificationUriComplete = c.verificationUriComplete,
                expiresInMinutes = (c.expiresInSec + 59) / 60,
            ),
            grant = grant,
        )
    }

    override suspend fun finish(begin: GithubBegin): String {
        val grant = begin.grant as DeviceGrant
        val session = AccountStore.finishGithubLogin(
            context.applicationContext,
            ProviderModelFactory.httpClient(),
            grant,
        )
        return session.label.ifBlank { session.accountId }
    }
}
