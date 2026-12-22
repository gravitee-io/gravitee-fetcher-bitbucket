## [3.0.6](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/3.0.5...3.0.6) (2026-12-22)


### Bug Fixes

* log only the origin of a Bitbucket redirect that is not followed ([9be64a4](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/9be64a42a84a6c9029b6222bdd59a92164efb5ee))
* only call the Bitbucket URLs allowed by the installation ([dff06e9](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/dff06e96cf71028df66edb0fe3f95e2d30be6666))
* refuse a ';' in the path of the Bitbucket URL and of the allowed entries ([5a47483](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/5a47483d4ec34fd4149f2fbd6585122e9b87aefb))
* report an ignored entry of the allowed Bitbucket URLs once ([15d4196](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/15d41969a39c5a6fbc290308121b71a1b4bc16e2))
* validate the path of the Bitbucket URL and of the allowed entries ([f8cad2a](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/f8cad2ae25559137714425b969261cb0ef2f335f))

## [3.0.5](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/3.0.4...3.0.5) (2026-12-18)


### Bug Fixes

* verify Bitbucket certificates against the JVM trust store ([e0a2216](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/e0a2216f9a026e0769ae741a82f2cbfa530db284))

## [3.0.4](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/3.0.3...3.0.4) (2026-12-18)


### Bug Fixes

* APIM-16900 harden how the Bitbucket fetcher builds and sends its requests ([#63](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/issues/63)) ([edd51de](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/edd51de5ae1fa0c1114344c8457c2f08298e4b66))

## [3.0.3](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/3.0.2...3.0.3) (2026-10-21)


### Bug Fixes

* pick the HTTPS proxy and port for any case of the https scheme ([c5b754b](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/c5b754bbfb6f61e97eeb4f695760a9940275121b))
* reset the request of a non-200 response to free its pooled connection ([4d8367d](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/4d8367d794985f4e03528a08d1bb7fd93f4a4391))
* reuse one Vert.x HTTP client across fetches ([b22ff64](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/b22ff6453feb3cf18f0acfea7bbcedd0f729d2cc))

## [3.0.2](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/3.0.1...3.0.2) (2026-07-20)


### Bug Fixes

* normalize filepath and clarify not-found error ([2cf3a1f](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/2cf3a1fa62c1097326b05e9d9f24e4ac2a78c622))

## [3.0.1](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/3.0.0...3.0.1) (2026-07-16)


### Bug Fixes

* encode basic auth credentials in UTF-8 ([32a5608](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/32a56085aa6415fbeba1c07cc16d87bfade95cd3))
* guide users to Atlassian API tokens in form labels and auth errors ([e8fa7e7](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/e8fa7e7b05b4dd6bab243ed457c96f66b6940c77))
* reject configuration when filepath is missing ([b055206](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/b055206a2815c9c799814bf14339aa11f3cfe813))

# [3.0.0](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/compare/2.1.1...3.0.0) (2026-07-15)


### Bug Fixes

* fail fetch when the connection stalls while reading the response ([4bd2c55](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/4bd2c55ec267d465de6555acf938825e05d047c7))
* log fetch errors once and unwrap the async exception wrapper ([5aa2577](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/5aa2577c64e8d270cb0f8a4bc3513f2c47074314))


### Features

* upgrade to vertx 5 ([d615328](https://github.com/gravitee-io/gravitee-fetcher-bitbucket/commit/d6153286073252b5eee174c3f4fa5db6613d53f1))


### BREAKING CHANGES

* compiled against Vert.x 5 (gravitee-bom 9.x), requires an APIM runtime on Vert.x 5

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
