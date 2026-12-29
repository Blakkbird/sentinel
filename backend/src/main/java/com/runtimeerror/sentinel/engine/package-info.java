/**
 * The decision engine: the heart of Sentinel.
 *
 * Every class in this package is plain Java. Nothing here imports Spring, a database
 * driver, Redis, or anything that touches the network. That is a deliberate rule:
 *
 *  - it can be unit tested in milliseconds with no infrastructure running
 *  - it behaves identically in the live API, in replay, and in tests
 *  - it can be read, and trusted, without knowing any framework
 *
 * Spring lives only at the edges of the application (HTTP, database, Redis) and calls
 * into this package. Code that needs a Spring import belongs in a different package.
 */
package com.runtimeerror.sentinel.engine;
