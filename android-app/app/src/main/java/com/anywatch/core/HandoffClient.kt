package com.anywatch.core

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json

class HandoffClient {
    private val client = HttpClient(CIO) {
        install(ContentNegotiation) {
            json(ProtocolConstants.json)
        }
        install(HttpTimeout) {
            connectTimeoutMillis = 2500
            requestTimeoutMillis = 5000
            socketTimeoutMillis = 5000
        }
    }

    suspend fun sendHandoff(
        targetIp: String,
        port: Int = ProtocolConstants.PORT_DEVICE_HTTP_WS,
        payload: HandoffPayload
    ): Result<HandoffResponse> = runCatching {
        val response = client.post("http://$targetIp:$port/handoff") {
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        if (!response.status.isSuccess()) {
            error("HTTP ${response.status.value} from $targetIp:$port/handoff")
        }
        response.body<HandoffResponse>()
    }

    suspend fun sendGameMode(
        targetIp: String,
        port: Int = ProtocolConstants.PORT_DEVICE_HTTP_WS,
        payload: GameModePayload
    ): Result<GameModeResponse> = runCatching {
        val response = client.post("http://$targetIp:$port/game-mode") {
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        if (!response.status.isSuccess()) {
            error("HTTP ${response.status.value} from $targetIp:$port/game-mode")
        }
        response.body<GameModeResponse>()
    }

    suspend fun checkHealth(
        targetIp: String,
        port: Int = ProtocolConstants.PORT_DEVICE_HTTP_WS
    ): Result<HealthResponse> = runCatching {
        val response = client.get("http://$targetIp:$port/health")
        if (!response.status.isSuccess()) {
            error("HTTP ${response.status.value}")
        }
        response.body<HealthResponse>()
    }

    fun close() {
        client.close()
    }
}
