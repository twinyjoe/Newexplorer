package com.newexplorer.core

import java.io.IOException

// dcerpc, which lists a server's shared folders, throws two exceptions of java.rmi. Android has no java.rmi.
// The build puts these in their place, in nosdk/desugar.

class MarshalException(message: String) : IOException(message)

class UnmarshalException(message: String, cause: Exception?) : IOException(message, cause) {
    constructor(message: String) : this(message, null)
}
