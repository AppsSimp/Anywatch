package com.anywatch.core

import android.app.KeyguardManager
import android.content.Context
import android.util.Log
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class KtorLocalServer(
    private val context: Context,
    private val settings: AnywatchSettings,
    private val activeAppProvider: () -> String?,
    private val onHandoffReceived: suspend (HandoffPayload) -> HandoffResponse,
    private val onGameModeReceived: suspend (GameModePayload) -> GameModeResponse
) {
    private var server: ApplicationEngine? = null
    private val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

    fun start(scope: CoroutineScope) {
        if (server != null) return

        scope.launch(Dispatchers.IO) {
            try {
                val engine = embeddedServer(
                    CIO,
                    port = ProtocolConstants.PORT_DEVICE_HTTP_WS,
                    host = "0.0.0.0"
                ) {
                    install(ContentNegotiation) {
                        json(ProtocolConstants.json)
                    }

                    routing {
                        get("/health") {
                            call.respond(
                                HttpStatusCode.OK,
                                HealthResponse(
                                    status = "ok",
                                    app = "anywatch",
                                    device_id = settings.deviceId
                                )
                            )
                        }

                        get("/status") {
                            call.respond(
                                HttpStatusCode.OK,
                                StatusResponse(
                                    is_locked = keyguardManager.isKeyguardLocked,
                                    active_app = activeAppProvider()
                                )
                            )
                        }

                        post("/handoff") {
                            try {
                                val payload = call.receive<HandoffPayload>()
                                val result = onHandoffReceived(payload)
                                call.respond(HttpStatusCode.OK, result)
                            } catch (e: Exception) {
                                Log.e(TAG, "POST /handoff error: ${e.message}", e)
                                call.respond(
                                    HttpStatusCode.BadRequest,
                                    mapOf("error" to (e.message ?: "Invalid handoff payload"))
                                )
                            }
                        }

                        post("/game-mode") {
                            try {
                                val payload = call.receive<GameModePayload>()
                                val result = onGameModeReceived(payload)
                                call.respond(HttpStatusCode.OK, result)
                            } catch (e: Exception) {
                                Log.e(TAG, "POST /game-mode error: ${e.message}", e)
                                call.respond(
                                    HttpStatusCode.BadRequest,
                                    mapOf("error" to (e.message ?: "Invalid game-mode payload"))
                                )
                            }
                        }
                    }
                }
                server = engine
                engine.start(wait = false)
                Log.i(TAG, "Ktor CIO server started on port ${ProtocolConstants.PORT_DEVICE_HTTP_WS}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start Ktor server: ${e.message}", e)
            }
        }
    }

    fun stop() {
        runCatching {
            server?.stop(gracePeriodMillis = 500, timeoutMillis = 1500)
        }
        server = null
    }

    companion object {
        private const val TAG = "KtorLocalServer"
    }
}
