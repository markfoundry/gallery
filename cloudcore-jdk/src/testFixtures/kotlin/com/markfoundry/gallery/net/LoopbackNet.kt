package com.markfoundry.gallery.net

/**
 * The loopback network of the tests and the debug harnesses: the one way to a transport that allows cleartext and to policies for a local
 * server, which stay out of the public API. Empty until the transport moves into this module; the app's tests already read it from here.
 */
object LoopbackNet
