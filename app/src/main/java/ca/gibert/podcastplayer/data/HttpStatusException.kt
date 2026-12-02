package ca.gibert.podcastplayer.data

import java.io.IOException

/** A server answered, but with a non-success HTTP status. */
class HttpStatusException(val code: Int, message: String = "HTTP $code") : IOException(message)
