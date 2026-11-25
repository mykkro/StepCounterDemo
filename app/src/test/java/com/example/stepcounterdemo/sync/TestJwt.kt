package com.example.stepcounterdemo.sync

import java.util.Base64

/** Unsigned JWT-shaped token carrying only a `sub` claim. */
fun fakeJwt(sub: String): String {
    val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"sub":"$sub"}""".toByteArray())
    return "header.$payload.sig"
}
