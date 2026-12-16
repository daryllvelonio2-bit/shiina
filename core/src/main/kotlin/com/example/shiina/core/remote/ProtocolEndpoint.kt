package com.example.shiina.core.remote

/**
 * Another protocol entry behind the same front door as the task API (the MCP the computer uses; the
 * implementation lives in core/mcp). remote only hands requests over by [path] and does not know the
 * protocol itself; the task service and phone tools it is given are the same ones the task API uses.
 */
interface ProtocolEndpoint {
    val path: String

    /** A request on this path was refused at the front door ([RemoteAccess]): answer in this protocol's format. */
    fun rejected(status: Int, message: String, headers: Map<String, String>): HttpResponse

    /**
     * [desk]: the path an utterance from another AI takes into the conversation front desk (null when the
     * phone has none). [onClient]: the client name the other side reported, recorded as a recent
     * connection.
     */
    fun handle(
        req: HttpRequest, service: RemoteTaskService, phone: PhoneTools, desk: ExternalDesk?, serverVersion: String, onClient: (String?) -> Unit,
    ): HttpResponse
}