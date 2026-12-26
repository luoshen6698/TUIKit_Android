package io.trtc.tuikit.chat.demo.xingdun.network

import io.trtc.tuikit.chat.app.BuildConfig
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class XingDunXyf01RoutesTest {
    @Test fun pilotIsStrictlyScopedToXuyinfangAndExplicitEnterpriseLookup() {
        val enabled = BuildConfig.XINGDUN_APP_CODE == "xuyinfang"
        val base = "https://api.xuyinfang365.bid/prod/im/v1/config/bootstrap?app=xuyinfang&client_platform=android"
        fun request(query: String) = Request.Builder().url("$base&$query")
            .header("X-App-Code", "xuyinfang").header("X-XingDun-Client-Platform", "android").build()
        val company = request("company_code=xyf01")
        val routes = XingDunXyf01Routes
        assertEquals(enabled, routes.applies("xyf01", 20046728))
        assertFalse(routes.applies("xyf01", 123))
        assertEquals(enabled, routes.applies("xyf888", 20046728))
        assertFalse(routes.applies("xyf999", 20046728))
        assertEquals(enabled, routes.isDirectory(company))
        assertEquals(enabled, routes.isDirectory(request("domain=api.xyft365.bid")))
        assertEquals(enabled, routes.isTransport("https://t-xyf01.jzxkgp.com/xyf01/prod/im/v1/auth/login".toHttpUrl()))
        for (bad in listOf("company_code=xyf999", "company_code=", "domain=api.xyft365.bid.evil.org",
            "company_code=xyf01&domain=other", "company_code=xyf01&company_code=other", "company_code=xyf01&app=baiyu",
            "company_code=xyf01&token=test")) {
            assertFalse(routes.isDirectory(request(bad)))
        }
        for (header in listOf("Authorization", "Cookie", "Origin", "X-App-Code", "X-XingDun-Client-Platform")) {
            assertFalse(routes.isDirectory(company.newBuilder().header(header, "other").build()))
        }
        assertFalse(routes.isDirectory(company.newBuilder().delete().build()))
        assertFalse(routes.isDirectory(company.newBuilder().url(company.url.newBuilder().host("other.example.com").build()).build()))
        for (host in listOf("api.jzxkgp.com", "api-xyf01-6.jzxkgp.com", "t-xyf01.jzxkgp.com.invalid")) {
            assertFalse(routes.isTransport("https://$host/xyf01/prod/im/v1/auth/login".toHttpUrl()))
        }
        val other = "https://api.xyft365.bid/prod/im/v1".toHttpUrl()
        assertEquals(listOf(other), endpointCandidates(other, listOf("https://api-xyf01-1.jzxkgp.com")))
    }
}
