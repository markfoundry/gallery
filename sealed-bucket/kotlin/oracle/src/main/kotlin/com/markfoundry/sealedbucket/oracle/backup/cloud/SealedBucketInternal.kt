package com.markfoundry.sealedbucket.oracle.backup.cloud

/**
 * Marks a declaration that is public only because another module of this package (the transport module and its test fixtures) needs it.
 * It is not part of the contract for a host app: using it is a compile error unless the module opts in, and the app never does.
 */
@RequiresOptIn(level = RequiresOptIn.Level.ERROR, message = "Internal to the sealed bucket package: a host app must not use this.")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.CONSTRUCTOR, AnnotationTarget.TYPEALIAS)
annotation class SealedBucketInternal
