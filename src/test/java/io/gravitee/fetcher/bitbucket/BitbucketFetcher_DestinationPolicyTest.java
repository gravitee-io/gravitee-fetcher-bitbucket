/*
 * Copyright © 2015 The Gravitee team (http://gravitee.io)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.gravitee.fetcher.bitbucket;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.gravitee.fetcher.api.DestinationForbiddenException;
import io.gravitee.fetcher.api.DestinationPolicy;
import io.gravitee.fetcher.api.FetcherException;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.net.NetServer;
import io.vertx.core.net.SelfSignedCertificate;
import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The host names used here end in .test, which never resolves: a fetch only succeeds if it connects to the address
 * the policy returned.
 */
@Timeout(value = 20, unit = TimeUnit.SECONDS)
class BitbucketFetcher_DestinationPolicyTest {

    @RegisterExtension
    static WireMockExtension wiremock = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    private static final String FILE_PATH = "/2.0/repositories/MyUserName/MyRepo/src/MyBranch/path/to/file";
    private static final String MOVED_PATH = "/2.0/repositories/MyUserName/MyRepo/src/MyBranch/moved";

    private Vertx vertx;

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
    }

    @AfterEach
    void tearDown() throws Exception {
        vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    @Test
    void should_connect_to_the_address_that_was_checked() throws Exception {
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(aResponse().withStatus(200).withBody("pinned")));
        BitbucketFetcher fetcher = fetcher("http://bitbucket.test:" + wiremock.getPort() + "/2.0", resolving(uri -> loopback()));

        assertThat(new String(fetcher.fetch().getContent().readAllBytes())).isEqualTo("pinned");
        wiremock.verify(getRequestedFor(urlEqualTo(FILE_PATH)).withHeader("Host", equalTo("bitbucket.test:" + wiremock.getPort())));
    }

    @Test
    void should_not_connect_when_the_policy_refuses_the_destination() {
        BitbucketFetcher fetcher = fetcher(
            wiremock.baseUrl() + "/2.0",
            resolving(uri -> {
                throw new DestinationForbiddenException("Private addresses are not allowed", null);
            })
        );

        assertThatThrownBy(fetcher::fetch)
            .isInstanceOf(DestinationForbiddenException.class)
            .hasMessage("Private addresses are not allowed");
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_check_every_redirect_hop_with_the_policy() throws Exception {
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(aResponse().withStatus(302).withHeader("Location", MOVED_PATH)));
        wiremock.stubFor(get(urlEqualTo(MOVED_PATH)).willReturn(aResponse().withStatus(200).withBody("moved")));
        List<String> checked = new CopyOnWriteArrayList<>();
        String base = "http://bitbucket.test:" + wiremock.getPort();
        BitbucketFetcher fetcher = fetcher(
            base + "/2.0",
            resolving(uri -> {
                checked.add(uri.toString());
                return loopback();
            })
        );

        assertThat(new String(fetcher.fetch().getContent().readAllBytes())).isEqualTo("moved");
        assertThat(checked).containsExactly(base + FILE_PATH, base + MOVED_PATH);
    }

    @Test
    void should_not_follow_a_redirect_the_policy_refuses() {
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(aResponse().withStatus(302).withHeader("Location", MOVED_PATH)));
        wiremock.stubFor(get(urlEqualTo(MOVED_PATH)).willReturn(aResponse().withStatus(200).withBody("moved")));
        BitbucketFetcher fetcher = fetcher(
            wiremock.baseUrl() + "/2.0",
            resolving(uri -> {
                if (uri.getPath().endsWith("/moved")) {
                    throw new DestinationForbiddenException("Refused", null);
                }
                return loopback();
            })
        );

        assertThatThrownBy(fetcher::fetch).isInstanceOf(DestinationForbiddenException.class);
        wiremock.verify(0, getRequestedFor(urlEqualTo(MOVED_PATH)));
    }

    @Test
    void should_keep_the_host_name_for_tls() throws Exception {
        SelfSignedCertificate certificate = SelfSignedCertificate.create("bitbucket.test");
        CompletableFuture<String> serverName = new CompletableFuture<>();
        HttpServer httpsServer = vertx
            .createHttpServer(new HttpServerOptions().setSsl(true).setSni(true).setKeyCertOptions(certificate.keyCertOptions()))
            .requestHandler(request -> {
                serverName.complete(request.connection().indicatedServerName());
                request.response().setStatusCode(200).end("over tls");
            })
            .listen(0)
            .toCompletionStage()
            .toCompletableFuture()
            .get(10, TimeUnit.SECONDS);
        BitbucketFetcher fetcher = fetcher("https://bitbucket.test:" + httpsServer.actualPort() + "/2.0", resolving(uri -> loopback()));

        assertThat(new String(fetcher.fetch().getContent().readAllBytes())).isEqualTo("over tls");
        assertThat(serverName.get(5, TimeUnit.SECONDS)).isEqualTo("bitbucket.test");
    }

    @Test
    void should_not_connect_when_the_policy_returns_no_address() {
        // localhost resolves: without the check, the client would resolve it itself and fetch the content.
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(aResponse().withStatus(200).withBody("unchecked")));
        BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + "/2.0", resolving(uri -> null));

        assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class).hasMessageContaining("returned no address");
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_check_the_destination_without_looking_it_up_through_the_system_proxy() throws Exception {
        CompletableFuture<String> proxyRequestLine = new CompletableFuture<>();
        NetServer proxy = proxy(proxyRequestLine, new AtomicInteger());
        AtomicInteger checks = new AtomicInteger();
        BitbucketFetcher fetcher = proxiedFetcher(
            "https://bitbucket.test/2.0",
            proxy.actualPort(),
            checking(uri -> checks.incrementAndGet())
        );

        assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class);
        assertThat(checks).hasValue(1);
        assertThat(proxyRequestLine.get(5, TimeUnit.SECONDS)).startsWith("CONNECT bitbucket.test:443 ");
    }

    @Test
    void should_not_reach_the_system_proxy_when_the_policy_refuses_the_destination() throws Exception {
        AtomicInteger connections = new AtomicInteger();
        NetServer proxy = proxy(new CompletableFuture<>(), connections);
        BitbucketFetcher fetcher = proxiedFetcher(
            "https://bitbucket.test/2.0",
            proxy.actualPort(),
            checking(uri -> {
                throw new DestinationForbiddenException("Refused", null);
            })
        );

        assertThatThrownBy(fetcher::fetch).isInstanceOf(DestinationForbiddenException.class);
        assertThat(connections).hasValue(0);
    }

    @FunctionalInterface
    private interface Resolver {
        InetAddress resolve(URI destination) throws FetcherException;
    }

    @FunctionalInterface
    private interface Checker {
        void check(URI destination) throws FetcherException;
    }

    /** A policy for direct connections: the fetcher must ask for the address it connects to. */
    private static DestinationPolicy resolving(Resolver resolver) {
        return new DestinationPolicy() {
            @Override
            public InetAddress resolve(URI destination) throws FetcherException {
                return resolver.resolve(destination);
            }

            @Override
            public void check(URI destination) {
                throw new AssertionError("A direct connection must use the checked address");
            }
        };
    }

    /** A policy for connections through a proxy, which resolves the host itself: any lookup here fails. */
    private static DestinationPolicy checking(Checker checker) {
        return new DestinationPolicy() {
            @Override
            public InetAddress resolve(URI destination) {
                throw new AssertionError("Only the proxy may look the host up");
            }

            @Override
            public void check(URI destination) throws FetcherException {
                checker.check(destination);
            }
        };
    }

    private static InetAddress loopback() throws FetcherException {
        try {
            return InetAddress.getByAddress("localhost", new byte[] { 127, 0, 0, 1 });
        } catch (Exception e) {
            throw new FetcherException("unreachable", e);
        }
    }

    private NetServer proxy(CompletableFuture<String> requestLine, AtomicInteger connections) throws Exception {
        return vertx
            .createNetServer()
            .connectHandler(socket -> {
                connections.incrementAndGet();
                socket.handler(buffer -> {
                    requestLine.complete(buffer.toString().lines().findFirst().orElse(""));
                    socket.close();
                });
            })
            .listen(0)
            .toCompletionStage()
            .toCompletableFuture()
            .get(10, TimeUnit.SECONDS);
    }

    private BitbucketFetcher proxiedFetcher(String bitbucketUrl, int proxyPort, DestinationPolicy policy) {
        BitbucketFetcher fetcher = fetcher(bitbucketUrl, policy);
        ((BitbucketFetcherConfiguration) fetcher.getConfiguration()).setUseSystemProxy(true);
        ReflectionTestUtils.setField(fetcher, "httpClientProxyType", "HTTP");
        ReflectionTestUtils.setField(fetcher, "httpClientProxyHttpsHost", "localhost");
        ReflectionTestUtils.setField(fetcher, "httpClientProxyHttpsPort", proxyPort);
        return fetcher;
    }

    private BitbucketFetcher fetcher(String bitbucketUrl, DestinationPolicy policy) {
        BitbucketFetcherConfiguration config = new BitbucketFetcherConfiguration();
        config.setFilepath("path/to/file");
        config.setUsername("MyUserName");
        config.setBitbucketUrl(bitbucketUrl);
        config.setBranchOrTag("MyBranch");
        config.setRepository("MyRepo");
        BitbucketFetcher fetcher = new BitbucketFetcher(config);
        ReflectionTestUtils.setField(fetcher, "httpClientTimeout", 5_000);
        ReflectionTestUtils.setField(fetcher, "vertx", vertx);
        ReflectionTestUtils.setField(fetcher, "destinationPolicy", policy);
        return fetcher;
    }
}
