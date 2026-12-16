package com.example.shiina.core.agent

import com.example.shiina.core.agent.ReplyLanguage.CHINESE
import com.example.shiina.core.agent.ReplyLanguage.JAPANESE
import com.example.shiina.core.agent.ReplyLanguage.Mismatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplyLanguageTest {
    private val latin = ReplyLanguage.Family("Latin script")
    private val english = "What Android version is this phone on, and how much storage is used?"

    // One English sentence at the start, then the whole body drifts into Korean (the Korean labels read were not translated)
    private val drifted = """
        Done — both pages checked.

        **안드로이드 버전: 14**
        - 기기: Phone X (모델 AB-1234), 시스템은 OEM OS 8.0, 보안 패치는 2024년 9월 1일
        **저장 공간 사용량**
        - 사용됨 **250.53 GB / 512 GB**, 사용 가능 261.47 GB
        - 앱이 167.7 GB, 사진과 동영상이 40.2 GB
        두 숫자는 서로 맞고, 저장 공간 페이지와 휴대전화 정보 페이지가 일치합니다.
    """.trimIndent()

    @Test fun driftedAnswerToEnglishGoalMismatches() {
        assertEquals(Mismatch(ReplyLanguage.KOREAN, latin), ReplyLanguage.mismatch(english, drifted))
    }

    @Test fun fullyChineseAnswerToEnglishGoalMismatches() {
        val answer = "\u5df2\u7ecf\u6253\u5f00\u8bbe\u7f6e\u770b\u8fc7\u4e86\uff1a\u5b89\u5353\u7248\u672c\u662f 14\uff0c\u5b58\u50a8\u5df2\u4f7f\u7528 250.53 GB\uff0c\u603b\u5171 512 GB\uff0c\u5269\u4f59 261.47 GB\uff0c\u4e24\u4e2a\u9875\u9762\u7684\u6570\u5b57\u5bf9\u5f97\u4e0a\u3002"
        assertEquals(Mismatch(CHINESE, latin), ReplyLanguage.mismatch(english, answer))
    }

    // English body, labels written as "translation (original)"
    @Test fun englishAnswerWithOriginalLabelsInParenthesesPasses() {
        val answer = """
            **Android version: 14**
            (from 안드로이드 버전 / About phone, where it lists Android 버전 14 and 보안 패치 2024-09-01)
            - 앱 (Apps): 167.7 GB
            - Storage used: 250.53 GB of 512 GB, with 261.47 GB free; the two pages agree with each other.
        """.trimIndent()
        assertNull(ReplyLanguage.mismatch(english, answer))
    }

    @Test fun englishAnswerQuotingManyOriginalLabelsPasses() {
        val answer = "Open \"설정\", then \"휴대전화 정보\" and tap \"저장 공간\". The page titled \"저장 공간 사용량\" shows that " +
            "250.53 GB is used (사용됨) and 261.47 GB is free (사용 가능 공간); the app list (앱 목록) takes most of it, " +
            "followed by photos (사진과 동영상) and the system (시스템 데이터)."
        assertNull(ReplyLanguage.mismatch(english, answer))
    }

    @Test fun koreanAnswerQuotingEnglishNamesToKoreanGoalPasses() {
        val answer = "이미 확인했습니다: Settings 에서 Wi-Fi 는 HomeNetwork 에 연결되어 있고, Bluetooth 는 꺼져 있고, Google Play 에는 " +
            "업데이트할 앱이 3개 있습니다. Android System WebView 는 최신 버전이고 Chrome 도 업데이트할 필요가 없습니다."
        assertNull(ReplyLanguage.mismatch("휴대전화의 네트워크와 앱 업데이트 상태를 확인해 줘", answer))
    }

    @Test fun answerListingOnlyForeignNamesPasses() {
        val answer = "Here are the apps on your home screen:\n- 카카오톡\n- 네이버\n- 쿠팡\n- 배달의민족\n- 토스\n- 당근\n- 유튜브\n- 인스타그램\n- 티맵\n- 넷플릭스"
        assertNull(ReplyLanguage.mismatch("Which apps are on my home screen?", answer))
        assertNull(ReplyLanguage.mismatch("Which apps are on my home screen?", "Apps: 카카오톡, 네이버, 쿠팡, 배달의민족, 토스, 당근, 유튜브, 인스타그램, 티맵"))
    }

    @Test fun shortAnswersNeverMismatch() {
        assertNull(ReplyLanguage.mismatch(english, "블루투스가 켜져 있습니다."))
        assertNull(ReplyLanguage.mismatch("블루투스가 켜져 있나 확인해 줘", "Bluetooth is on."))
    }

    @Test fun emptyOrTinyUserMessageNeverMismatches() {
        assertNull(ReplyLanguage.mismatch("", drifted))
        assertNull(ReplyLanguage.mismatch("  14  ", drifted))
    }

    @Test fun sameFamilyNeverMismatches() {
        assertNull(ReplyLanguage.mismatch("안드로이드 버전은 얼마고 저장 공간은 얼마나 썼어", drifted))
        val english = "I opened Settings and checked both pages: the phone runs Android 14, and 250.53 GB of 512 GB is used, " +
            "leaving 261.47 GB free. The numbers on the storage page match the ones on the about page."
        assertNull(ReplyLanguage.mismatch("What Android version is this phone on?", english))
    }

    @Test fun japaneseIsTellFromChineseByKana() {
        val japanese = "\u8a2d\u5b9a\u3092\u958b\u3044\u3066\u78ba\u8a8d\u3057\u307e\u3057\u305f\u3002\u30a2\u30f3\u30c9\u30ed\u30a4\u30c9\u306e\u30d0\u30fc\u30b8\u30e7\u30f3\u306f14\u3067\u3001\u30b9\u30c8\u30ec\u30fc\u30b8\u306f250\u30ae\u30ac\u30d0\u30a4\u30c8\u4f7f\u308f\u308c\u3066\u3044\u307e\u3059\u3002"
        assertEquals(JAPANESE, ReplyLanguage.units(japanese, skipNames = false).keys.single())
        // Japanese question, Chinese answer: different families
        assertEquals(Mismatch(CHINESE, JAPANESE), ReplyLanguage.mismatch("\u30a2\u30f3\u30c9\u30ed\u30a4\u30c9\u306e\u30d0\u30fc\u30b8\u30e7\u30f3\u3092\u6559\u3048\u3066\u304f\u3060\u3055\u3044", "\u5df2\u7ecf\u6253\u5f00\u8bbe\u7f6e\u770b\u8fc7\u4e86\uff1a\u5b89\u5353\u7248\u672c\u662f 14\uff0c\u5b58\u50a8\u5df2\u4f7f\u7528 250.53 GB\uff0c\u603b\u5171 512 GB\uff0c\u5269\u4f59 261.47 GB\u3002"))
        // Japanese question, Japanese answer
        assertNull(ReplyLanguage.mismatch("\u30a2\u30f3\u30c9\u30ed\u30a4\u30c9\u306e\u30d0\u30fc\u30b8\u30e7\u30f3\u3092\u6559\u3048\u3066\u304f\u3060\u3055\u3044", japanese))
        // English question, Japanese answer
        assertEquals(Mismatch(JAPANESE, latin), ReplyLanguage.mismatch(english, japanese))
    }

    @Test fun codeUrlsAndQuotesAreIgnored() {
        val stripped = ReplyLanguage.stripQuoted("look at `설정 페이지` and https://example.com/경로 and “따옴표 안” \"double quotes\" (밖(안)층) <tag>")
        assertEquals(setOf("look", "at", "and"), stripped.split(Regex("\\s+")).filter(String::isNotBlank).toSet())
    }

    // Han counts per character, Latin per word; abbreviations and units with no lowercase letter do not count
    @Test fun unitsAreFairAcrossScripts() {
        assertEquals(mapOf(CHINESE to 4), ReplyLanguage.units("\u6253\u5f00\u8bbe\u7f6e", skipNames = false))
        assertEquals(mapOf(latin to 2), ReplyLanguage.units("Open Settings 512 GB OS", skipNames = false))
        assertEquals(mapOf(ReplyLanguage.KOREAN to 2), ReplyLanguage.units("설정 열기", skipNames = false))
    }
}