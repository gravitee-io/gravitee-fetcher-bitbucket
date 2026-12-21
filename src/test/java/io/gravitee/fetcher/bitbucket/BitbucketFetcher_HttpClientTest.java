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
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.gravitee.fetcher.api.FetcherException;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.internal.VertxInternal;
import io.vertx.core.net.NetServer;
import io.vertx.core.net.SelfSignedCertificate;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

class BitbucketFetcher_HttpClientTest {

    @RegisterExtension
    static WireMockExtension wiremock = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    @RegisterExtension
    static WireMockExtension otherOrigin = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    private static final String FILE_PATH = "/2.0/repositories/MyUserName/MyRepo/src/MyBranch/path/to/file";
    private static final String MOVED_PATH = "/2.0/repositories/MyUserName/MyRepo/src/MyBranch/moved";

    private Vertx vertx;

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
        logs.start();
        fetcherLogger().addAppender(logs);
        wiremock.stubFor(
            get(urlEqualTo("/2.0/repositories/MyUserName/MyRepo/src/MyBranch/path/to/file")).willReturn(
                aResponse().withStatus(200).withBody("ok")
            )
        );
        wiremock.stubFor(
            get(urlEqualTo("/2.0/repositories/MyUserName/MyRepo/src/MyBranch/missing")).willReturn(aResponse().withStatus(404))
        );
    }

    @AfterEach
    void tearDown() throws Exception {
        fetcherLogger().detachAppender(logs);
        vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    @Test
    void should_reuse_one_http_client_across_fetches() throws Exception {
        for (int i = 0; i < 10; i++) {
            fetcher("path/to/file", 10_000).fetch();
            assertThatThrownBy(fetcher("missing", 10_000)::fetch).isInstanceOf(FetcherException.class);
        }

        assertThat(registeredHttpClients()).isEqualTo(1);
    }

    @Test
    void should_not_share_a_client_between_fetches_with_and_without_system_proxy() throws Exception {
        fetcher("path/to/file", 10_000).fetch();

        BitbucketFetcher proxied = fetcher("path/to/file", 10_000);
        ((BitbucketFetcherConfiguration) proxied.getConfiguration()).setUseSystemProxy(true);
        ReflectionTestUtils.setField(proxied, "httpClientProxyType", "HTTP");
        ReflectionTestUtils.setField(proxied, "httpClientProxyHttpHost", "localhost");
        // Nothing listens there: the fetch fails, but only after its client has been built.
        ReflectionTestUtils.setField(proxied, "httpClientProxyHttpPort", 1);
        assertThatThrownBy(proxied::fetch).isInstanceOf(FetcherException.class);

        assertThat(registeredHttpClients()).isEqualTo(2);
    }

    @Test
    void should_not_share_a_client_between_fetches_with_different_timeouts() throws Exception {
        fetcher("path/to/file", 10_000).fetch();
        fetcher("path/to/file", 5_000).fetch();

        assertThat(registeredHttpClients()).isEqualTo(2);
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void should_use_https_proxy_and_port_for_an_upper_case_https_scheme() throws Exception {
        CompletableFuture<String> proxyRequestLine = new CompletableFuture<>();
        NetServer httpsProxy = vertx
            .createNetServer()
            .connectHandler(socket ->
                socket.handler(buffer -> {
                    proxyRequestLine.complete(buffer.toString().lines().findFirst().orElse(""));
                    socket.close();
                })
            )
            .listen(0)
            .toCompletionStage()
            .toCompletableFuture()
            .get(10, TimeUnit.SECONDS);

        BitbucketFetcher fetcher = fetcher("path/to/file", 5_000);
        BitbucketFetcherConfiguration config = (BitbucketFetcherConfiguration) fetcher.getConfiguration();
        config.setBitbucketUrl("HTTPS://gravitee.invalid/2.0");
        allow(fetcher, "https://gravitee.invalid/2.0");
        config.setUseSystemProxy(true);
        ReflectionTestUtils.setField(fetcher, "httpClientProxyType", "HTTP");
        ReflectionTestUtils.setField(fetcher, "httpClientProxyHttpHost", "localhost");
        // Nothing listens there: picking the HTTP proxy fails without reaching the HTTPS one.
        ReflectionTestUtils.setField(fetcher, "httpClientProxyHttpPort", 1);
        ReflectionTestUtils.setField(fetcher, "httpClientProxyHttpsHost", "localhost");
        ReflectionTestUtils.setField(fetcher, "httpClientProxyHttpsPort", httpsProxy.actualPort());

        assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class);
        assertThat(proxyRequestLine.get(5, TimeUnit.SECONDS)).startsWith("CONNECT gravitee.invalid:443 ");
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void should_release_the_connection_of_a_404_response_without_waiting_for_its_body() throws Exception {
        should_release_the_connection_of_a_non_200_response_without_waiting_for_its_body(404);
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void should_release_the_connection_of_a_500_response_without_waiting_for_its_body() throws Exception {
        should_release_the_connection_of_a_non_200_response_without_waiting_for_its_body(500);
    }

    private void should_release_the_connection_of_a_non_200_response_without_waiting_for_its_body(int status) throws Exception {
        wiremock.stubFor(
            get(urlEqualTo("/2.0/repositories/MyUserName/MyRepo/src/MyBranch/slow-error")).willReturn(
                aResponse().withStatus(status).withBody("x".repeat(200_000)).withChunkedDribbleDelay(100, 20_000)
            )
        );

        // Enough failures to take every connection of the pool if their bodies kept them busy.
        for (int i = 0; i < 20; i++) {
            assertThatThrownBy(fetcher("slow-error", 3_000)::fetch).isInstanceOf(FetcherException.class);
        }

        assertThat(fetcher("path/to/file", 3_000).fetch().getContent()).isNotNull();
    }

    @Test
    void should_follow_a_same_origin_redirect_with_its_credentials() throws Exception {
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(redirectTo(wiremock.baseUrl() + MOVED_PATH)));
        wiremock.stubFor(get(urlEqualTo(MOVED_PATH)).willReturn(aResponse().withStatus(200).withBody("moved")));
        BitbucketFetcher fetcher = fetcherWithCredentials();

        assertThat(new String(fetcher.fetch().getContent().readAllBytes())).isEqualTo("moved");
        wiremock.verify(getRequestedFor(urlEqualTo(MOVED_PATH)).withHeader("Authorization", matching("Basic .+")));
    }

    @Test
    void should_not_follow_a_redirect_to_another_host() {
        otherOrigin.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody("other origin")));
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(redirectTo("http://127.0.0.1:" + otherOrigin.getPort() + "/other/path")));

        assertThatThrownBy(fetcher("path/to/file", 10_000)::fetch).isInstanceOf(FetcherException.class);
        otherOrigin.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_not_follow_a_redirect_to_another_host_on_the_same_port() {
        wiremock.stubFor(get(urlEqualTo("/other/path")).willReturn(aResponse().withStatus(200).withBody("other origin")));
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(redirectTo("http://127.0.0.1:" + wiremock.getPort() + "/other/path")));

        assertThatThrownBy(fetcher("path/to/file", 10_000)::fetch)
            .isInstanceOf(FetcherException.class)
            .hasMessageContaining("another origin");
        wiremock.verify(0, getRequestedFor(urlEqualTo("/other/path")));
    }

    @Test
    void should_not_follow_a_redirect_to_another_scheme_on_the_same_host_and_port() {
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(redirectTo("https://localhost:" + wiremock.getPort() + MOVED_PATH)));

        assertThatThrownBy(fetcher("path/to/file", 10_000)::fetch)
            .isInstanceOf(FetcherException.class)
            .hasMessageContaining("another origin");
    }

    @Test
    void should_log_only_the_origin_of_a_refused_redirect() {
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(redirectTo(otherOrigin.baseUrl() + "/storage/file?signature=signed-value")));

        assertThatThrownBy(fetcher("path/to/file", 10_000)::fetch).isInstanceOf(FetcherException.class);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .anyMatch(message -> message.contains("localhost:" + otherOrigin.getPort()))
            .noneMatch(message -> message.contains("signed-value") || message.contains("/storage/file"));
    }

    @Test
    void should_not_log_an_invalid_redirect_location() {
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(redirectTo("http://invalid host/storage/file?signature=signed-value")));

        assertThatThrownBy(fetcher("path/to/file", 10_000)::fetch).isInstanceOf(FetcherException.class);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .isNotEmpty()
            .noneMatch(message -> message.contains("signed-value") || message.contains("/storage/file"));
    }

    @Test
    void should_not_forward_authorization_to_another_origin_on_redirect() {
        otherOrigin.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody("other origin")));
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(redirectTo(otherOrigin.baseUrl() + "/other/path")));

        assertThatThrownBy(fetcherWithCredentials()::fetch).isInstanceOf(FetcherException.class);
        otherOrigin.verify(0, anyRequestedFor(anyUrl()).withHeader("Authorization", matching(".*")));
        otherOrigin.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void should_not_follow_a_redirect_from_https_to_http() throws Exception {
        wiremock.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody("other origin")));
        // WireMock's certificate does not name localhost, which the client verifies.
        SelfSignedCertificate certificate = SelfSignedCertificate.create("localhost");
        HttpServer httpsServer = httpsServer(certificate, request ->
            request.response().setStatusCode(302).putHeader("Location", wiremock.baseUrl() + MOVED_PATH).end()
        );
        BitbucketFetcher fetcher = fetcherWithCredentials();
        ((BitbucketFetcherConfiguration) fetcher.getConfiguration()).setBitbucketUrl(
            "https://localhost:" + httpsServer.actualPort() + "/2.0"
        );
        allow(fetcher, "https://localhost:" + httpsServer.actualPort() + "/2.0");

        withTrustStore(certificate, () ->
            assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class).hasMessageContaining("another origin")
        );
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void should_refuse_a_certificate_the_jvm_does_not_trust() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer httpsServer = httpsServer(SelfSignedCertificate.create("localhost"), request -> {
            requests.incrementAndGet();
            request.response().end("content");
        });
        BitbucketFetcher fetcher = fetcherWithCredentials();
        ((BitbucketFetcherConfiguration) fetcher.getConfiguration()).setBitbucketUrl(
            "https://localhost:" + httpsServer.actualPort() + "/2.0"
        );
        allow(fetcher, "https://localhost:" + httpsServer.actualPort() + "/2.0");

        assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class);
        assertThat(requests).hasValue(0);
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void should_trust_a_certificate_added_to_the_jvm_trust_store() throws Exception {
        SelfSignedCertificate certificate = SelfSignedCertificate.create("localhost");
        HttpServer httpsServer = httpsServer(certificate, request -> request.response().end("content"));
        BitbucketFetcher fetcher = fetcherWithCredentials();
        ((BitbucketFetcherConfiguration) fetcher.getConfiguration()).setBitbucketUrl(
            "https://localhost:" + httpsServer.actualPort() + "/2.0"
        );
        allow(fetcher, "https://localhost:" + httpsServer.actualPort() + "/2.0");

        withTrustStore(certificate, () -> assertThat(new String(fetcher.fetch().getContent().readAllBytes())).isEqualTo("content"));
    }

    @Test
    void should_revalidate_the_redirect_target() {
        otherOrigin.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody("other origin")));
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(redirectTo(MOVED_PATH)));
        wiremock.stubFor(get(urlEqualTo(MOVED_PATH)).willReturn(redirectTo(otherOrigin.baseUrl() + "/other/path")));

        assertThatThrownBy(fetcherWithCredentials()::fetch).isInstanceOf(FetcherException.class);
        wiremock.verify(1, getRequestedFor(urlEqualTo(MOVED_PATH)));
        otherOrigin.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_stop_after_the_maximum_number_of_redirects() {
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(redirectTo(FILE_PATH)));

        assertThatThrownBy(fetcher("path/to/file", 10_000)::fetch).isInstanceOf(FetcherException.class);
        wiremock.verify(4, getRequestedFor(urlEqualTo(FILE_PATH)));
    }

    @Test
    void should_reject_query_in_base_url() {
        BitbucketFetcher fetcher = fetcher("path/to/file", 10_000);
        ((BitbucketFetcherConfiguration) fetcher.getConfiguration()).setBitbucketUrl(wiremock.baseUrl() + "/other/path?x=");

        assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class);
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_reject_fragment_in_base_url() {
        BitbucketFetcher fetcher = fetcher("path/to/file", 10_000);
        ((BitbucketFetcherConfiguration) fetcher.getConfiguration()).setBitbucketUrl(wiremock.baseUrl() + "/other/path#");

        assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class);
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_reject_user_info_in_base_url() {
        BitbucketFetcher fetcher = fetcher("path/to/file", 10_000);
        ((BitbucketFetcherConfiguration) fetcher.getConfiguration()).setBitbucketUrl(
            "http://user:secret@localhost:" + wiremock.getPort() + "/2.0"
        );

        assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class);
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_refuse_a_base_url_that_is_not_http_or_https_or_has_no_host() {
        for (String url : new String[] { "file:///etc/passwd", "ftp://localhost:" + wiremock.getPort() + "/2.0", "http:/2.0", "/2.0" }) {
            BitbucketFetcher fetcher = fetcher("path/to/file", 10_000);
            ((BitbucketFetcherConfiguration) fetcher.getConfiguration()).setBitbucketUrl(url);

            assertThatThrownBy(fetcher::fetch).as(url).isInstanceOf(FetcherException.class);
        }
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_refuse_dot_segments_in_the_repository_fields() {
        String[][] cases = {
            { "..", "MyRepo", "MyBranch", "path/to/file" },
            { "MyUserName", ".", "MyBranch", "path/to/file" },
            { "MyUserName", "MyRepo", "../../../other", "path/to/file" },
            { "MyUserName", "MyRepo", "MyBranch", "docs/../../../../other/path" },
        };
        for (String[] fields : cases) {
            BitbucketFetcher fetcher = fetcher(fields[3], 10_000);
            BitbucketFetcherConfiguration config = (BitbucketFetcherConfiguration) fetcher.getConfiguration();
            config.setUsername(fields[0]);
            config.setRepository(fields[1]);
            config.setBranchOrTag(fields[2]);

            assertThatThrownBy(fetcher::fetch).as(String.join(",", fields)).isInstanceOf(FetcherException.class);
        }
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_encode_the_repository_fields_as_path_segments() throws Exception {
        wiremock.stubFor(
            get(urlEqualTo("/2.0/repositories/My%20User/My%3FRepo/src/release/1.0/docs/my%20file%231.md")).willReturn(
                aResponse().withStatus(200).withBody("encoded")
            )
        );
        BitbucketFetcher fetcher = fetcher("docs/my file#1.md", 10_000);
        BitbucketFetcherConfiguration config = (BitbucketFetcherConfiguration) fetcher.getConfiguration();
        config.setUsername("My User");
        config.setRepository("My?Repo");
        config.setBranchOrTag("release/1.0");

        assertThat(new String(fetcher.fetch().getContent().readAllBytes())).isEqualTo("encoded");
    }

    @Test
    void should_not_encode_again_a_value_already_encoded() throws Exception {
        wiremock.stubFor(
            get(urlEqualTo("/2.0/repositories/MyUserName/MyRepo/src/MyBranch/docs/my%20file.md")).willReturn(
                aResponse().withStatus(200).withBody("encoded once")
            )
        );

        assertThat(new String(fetcher("docs/my%20file.md", 10_000).fetch().getContent().readAllBytes())).isEqualTo("encoded once");
    }

    @Test
    void should_encode_a_percent_sign_that_starts_no_escape() throws Exception {
        wiremock.stubFor(
            get(urlEqualTo("/2.0/repositories/MyUserName/MyRepo/src/MyBranch/docs/100%25.md")).willReturn(
                aResponse().withStatus(200).withBody("percent")
            )
        );

        assertThat(new String(fetcher("docs/100%.md", 10_000).fetch().getContent().readAllBytes())).isEqualTo("percent");
    }

    @Test
    void should_refuse_an_encoded_dot_segment() {
        for (String filepath : new String[] { "docs/%2e%2e/other", "docs/%2E/other", "docs/.%2E/other" }) {
            assertThatThrownBy(fetcher(filepath, 10_000)::fetch).as(filepath).isInstanceOf(FetcherException.class);
        }
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_refuse_an_encoded_path_separator() {
        for (String filepath : new String[] { "docs/..%2F../other", "docs/a%2fb", "docs/..%5C../other", "docs/a%5cb" }) {
            assertThatThrownBy(fetcher(filepath, 10_000)::fetch).as(filepath).isInstanceOf(FetcherException.class);
        }
        for (String name : new String[] { "my/workspace", "my\\workspace", "my%2Fworkspace" }) {
            BitbucketFetcher workspace = fetcher("path/to/file", 10_000);
            ((BitbucketFetcherConfiguration) workspace.getConfiguration()).setUsername(name);
            assertThatThrownBy(workspace::fetch).as(name).isInstanceOf(FetcherException.class);

            BitbucketFetcher repository = fetcher("path/to/file", 10_000);
            ((BitbucketFetcherConfiguration) repository.getConfiguration()).setRepository(name);
            assertThatThrownBy(repository::fetch).as(name).isInstanceOf(FetcherException.class);
        }
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_refuse_a_branch_or_file_path_without_any_segment() {
        BitbucketFetcher noBranch = fetcher("path/to/file", 10_000);
        ((BitbucketFetcherConfiguration) noBranch.getConfiguration()).setBranchOrTag("/");

        assertThatThrownBy(noBranch::fetch).isInstanceOf(FetcherException.class);
        assertThatThrownBy(fetcher("//", 10_000)::fetch).isInstanceOf(FetcherException.class);
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_request_the_root_for_a_redirect_location_without_path() throws Exception {
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(redirectTo(wiremock.baseUrl())));
        wiremock.stubFor(get(urlEqualTo("/")).willReturn(aResponse().withStatus(200).withBody("root")));

        assertThat(new String(fetcher("path/to/file", 10_000).fetch().getContent().readAllBytes())).isEqualTo("root");
    }

    @Test
    void should_not_expose_remote_status_line_in_error() {
        wiremock.stubFor(get(urlEqualTo(FILE_PATH)).willReturn(aResponse().withStatus(418).withStatusMessage("Teapot")));

        Throwable thrown = catchThrowable(fetcher("path/to/file", 10_000)::fetch);

        assertThat(thrown).isInstanceOf(FetcherException.class);
        assertThat(thrown.getMessage()).doesNotContain("Teapot").doesNotContain("418");
    }

    @Test
    void should_not_expose_connection_errors_in_error() {
        BitbucketFetcher fetcher = fetcher("path/to/file", 10_000);
        // Nothing listens there.
        ((BitbucketFetcherConfiguration) fetcher.getConfiguration()).setBitbucketUrl("http://localhost:1/2.0");
        allow(fetcher, "http://localhost:1/2.0");

        Throwable thrown = catchThrowable(fetcher::fetch);

        assertThat(thrown).isInstanceOf(FetcherException.class);
        assertThat(thrown.getMessage()).doesNotContainIgnoringCase("refused").doesNotContain("localhost");
    }

    private static Logger fetcherLogger() {
        return (Logger) LoggerFactory.getLogger(BitbucketFetcher.class);
    }

    private static ResponseDefinitionBuilder redirectTo(String location) {
        return aResponse().withStatus(302).withHeader("Location", location);
    }

    private HttpServer httpsServer(SelfSignedCertificate certificate, Handler<HttpServerRequest> handler) throws Exception {
        return vertx
            .createHttpServer(new HttpServerOptions().setSsl(true).setKeyCertOptions(certificate.keyCertOptions()))
            .requestHandler(handler)
            .listen(0)
            .toCompletionStage()
            .toCompletableFuture()
            .get(10, TimeUnit.SECONDS);
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    /** Trusts the certificate the way an operator would: through the JVM's own trust store setting. */
    private static void withTrustStore(SelfSignedCertificate certificate, ThrowingRunnable body) throws Exception {
        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        try (InputStream pem = Files.newInputStream(Path.of(certificate.certificatePath()))) {
            trustStore.setCertificateEntry("test", CertificateFactory.getInstance("X.509").generateCertificate(pem));
        }
        Path file = Files.createTempFile("truststore", ".p12");
        try (OutputStream out = Files.newOutputStream(file)) {
            trustStore.store(out, "changeit".toCharArray());
        }
        String previousStore = System.getProperty("javax.net.ssl.trustStore");
        String previousPassword = System.getProperty("javax.net.ssl.trustStorePassword");
        System.setProperty("javax.net.ssl.trustStore", file.toString());
        System.setProperty("javax.net.ssl.trustStorePassword", "changeit");
        try {
            body.run();
        } finally {
            restore("javax.net.ssl.trustStore", previousStore);
            restore("javax.net.ssl.trustStorePassword", previousPassword);
            Files.deleteIfExists(file);
        }
    }

    private static void restore(String property, String value) {
        if (value == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, value);
        }
    }

    private BitbucketFetcher fetcherWithCredentials() {
        BitbucketFetcher fetcher = fetcher("path/to/file", 10_000);
        BitbucketFetcherConfiguration config = (BitbucketFetcherConfiguration) fetcher.getConfiguration();
        config.setLogin("john.doe@example.com");
        config.setPassword("my-api-token");
        return fetcher;
    }

    /**
     * Vert.x keeps every client it creates in the private {@code children} map of its owner's close future, and
     * only releases them when that owner closes. Counting them is the only way to observe from a test that a
     * client is retained for the whole life of the node rather than released after the call that created it.
     */
    private long registeredHttpClients() throws Exception {
        Object closeFuture = ((VertxInternal) vertx).closeFuture();
        Field childrenField = closeFuture.getClass().getDeclaredField("children");
        childrenField.setAccessible(true);
        Map<?, ?> children = (Map<?, ?>) childrenField.get(closeFuture);
        return children == null ? 0 : children.keySet().stream().filter(HttpClient.class::isInstance).count();
    }

    private BitbucketFetcher fetcher(String filepath, int timeoutMs) {
        BitbucketFetcherConfiguration config = new BitbucketFetcherConfiguration();
        config.setFilepath(filepath);
        config.setUsername("MyUserName");
        config.setBitbucketUrl(wiremock.baseUrl() + "/2.0");
        config.setBranchOrTag("MyBranch");
        config.setRepository("MyRepo");
        BitbucketFetcher fetcher = new BitbucketFetcher(config);
        ReflectionTestUtils.setField(fetcher, "httpClientTimeout", timeoutMs);
        ReflectionTestUtils.setField(fetcher, "vertx", vertx);
        allow(fetcher, wiremock.baseUrl() + "/2.0");
        return fetcher;
    }

    private static void allow(BitbucketFetcher fetcher, String allowedUrls) {
        ReflectionTestUtils.setField(fetcher, "allowedUrls", allowedUrls);
    }
}
