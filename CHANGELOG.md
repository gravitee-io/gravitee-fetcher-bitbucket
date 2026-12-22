## [2.1.2](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/2.1.1...2.1.2) (2026-12-22)


### Bug Fixes

* harden how the Bitbucket fetcher builds and sends its requests ([90ef61a](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/90ef61a1e19bc36d8f1284ab0eaa4f567c150c57)), closes [#63](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/issues/63)
* only call the Bitbucket URLs allowed by the installation ([347d245](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/347d24518cc26b9c3f88e89914a3768685c5d66b)), closes [#66](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/issues/66)
* verify Bitbucket certificates against the JVM trust store ([444cb5e](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/444cb5e5d7eb42f2dc9a8bdabe6a46aaf60872d9)), closes [#65](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/issues/65)

## [2.1.1](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/2.1.0...2.1.1) (2024-09-11)


### Bug Fixes

* improve schema form ([2175e45](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/2175e4596fab3847212d9bb46196356fb5d42520))

# [2.1.0](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/2.0.1...2.1.0) (2024-09-03)


### Features

* improve fetchCron field ([b0e4059](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/b0e4059b756658535b93f4a2997e1ee6e2cc7573))

## [2.0.1](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/2.0.0...2.0.1) (2024-06-10)


### Bug Fixes

* **deps:** update dependency org.wiremock:wiremock-standalone to v3.6.0 ([942e8b2](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/942e8b261305d75d59d187fc3ce30cffff4c3d65))
* use right scope for lib ([9b53dfe](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/9b53dfe9578ee1942ca3cc58e5ac40ad54a8036f))

# [2.0.0](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/1.7.1...2.0.0) (2024-06-05)


### chore

* bump dependencies ([89805b8](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/89805b8ef0af6d48644e2ff14666631da1b079ad))


### BREAKING CHANGES

* require JDK 17

## [1.7.1](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/1.7.0...1.7.1) (2023-03-30)


### Bug Fixes

* use url path in client options ([9374568](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/9374568c5a8d6adce7d244c9b43fa2e79c5b2dbc))
