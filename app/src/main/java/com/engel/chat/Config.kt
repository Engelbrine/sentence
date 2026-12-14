package com.engel.chat

object Config {
    // The app reads the server's current address from this link, so nobody
    // has to type an IP or a link. It works from anywhere in the world.
    const val ADDRESS_URL = "https://gist.githubusercontent.com/Engelbrine/6f06dc6075f7661c45762199734b5171/raw/server.txt"

    // Optional: a permanent address (e.g. your own domain). If set, it is
    // used directly and ADDRESS_URL is ignored.
    const val DIRECT_SERVER = ""
}
