package com.example.ifm.config;

import lombok.extern.slf4j.Slf4j;
import org.apache.cxf.endpoint.Client;
import org.apache.cxf.frontend.ClientProxy;
import org.apache.cxf.transport.http.HTTPConduit;
import org.apache.cxf.transports.http.configuration.HTTPClientPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

// ── Jakarta EE (Spring Boot 3.x / CXF 4.x) ───────────────────────────────────
// If you see "javax.xml.ws does not exist" — you are on CXF 3.x (wrong version).
// CXF 4.x is required for Spring Boot 3.x.
import jakarta.xml.ws.BindingProvider;

import java.util.List;
import java.util.Map;

/**
 * CXF SOAP client bean for IFM EventHandlerService.
 *
 * ─── IMPORTANT — replace placeholder imports after wsdl2java ─────────────────
 * After running: ./gradlew generateCodeFromWsdl
 *
 * Add these imports (actual class names from generated code):
 *   import com.example.ifm.generated.EventHandlerService;
 *   import com.example.ifm.generated.EHProxy;           // or IFMEventHandlerPort
 *
 * Then replace the two placeholder lines in ifmPort() marked with TODO.
 * ─────────────────────────────────────────────────────────────────────────────
 *
 * Authentication:
 *   IFM uses header-based auth. Set IFM_AUTH_TOKEN env var.
 *   See: Actimize AIS Installation and Setup Guide → Authentication section.
 *
 * SSL:
 *   One-way SSL (server cert only) and Two-way SSL (mutual TLS) are both
 *   supported. Uncomment and configure the SSL block below.
 */
@Slf4j
@Configuration
public class IFMClientConfig {

    @Value("${ifm.endpoint.url}")
    private String endpointUrl;

    @Value("${ifm.timeouts.connect-ms:3000}")
    private long connectTimeoutMs;

    @Value("${ifm.timeouts.receive-ms:8000}")
    private long receiveTimeoutMs;

    @Value("${ifm.auth.token:}")
    private String authToken;

    @Value("${ifm.auth.header-name:Authorization}")
    private String authHeaderName;

    @Value("${ifm.ssl.enabled:false}")
    private boolean sslEnabled;

    @Bean
    public EHProxy ifmPort() {

        // TODO: Replace with generated class after wsdl2java
        // EventHandlerService service = new EventHandlerService();
        // EHProxy port = service.getEventHandlerServiceHttpPort();
        //
        // The generated service class is named EventHandlerService (from WSDL).
        // The port accessor method name is in the generated EventHandlerService class —
        // look for the method returning EHProxy (or IFMEventHandlerPort if you used
        // the class name override in bindings.xml).

        EventHandlerService service = new EventHandlerService();   // TODO: generated
        EHProxy port = service.getEventHandlerServiceHttpPort();   // TODO: generated

        // ── Override AIS endpoint URL ─────────────────────────────────────────
        BindingProvider bp = (BindingProvider) port;
        bp.getRequestContext().put(
                BindingProvider.ENDPOINT_ADDRESS_PROPERTY, endpointUrl);

        // ── Header-based authentication ───────────────────────────────────────
        if (StringUtils.hasText(authToken)) {
            // Jakarta EE style header injection via CXF request context
            bp.getRequestContext().put(
                    "jakarta.xml.ws.http.request.headers",
                    Map.of(authHeaderName, List.of(authToken)));
            log.info("IFM auth header [{}] configured", authHeaderName);
        }

        // ── HTTP timeouts ─────────────────────────────────────────────────────
        Client client = ClientProxy.getClient(port);
        HTTPConduit conduit = (HTTPConduit) client.getConduit();

        HTTPClientPolicy policy = new HTTPClientPolicy();
        policy.setConnectionTimeout(connectTimeoutMs);
        policy.setReceiveTimeout(receiveTimeoutMs);
        // Disable chunked transfer — some AIS versions reject it
        policy.setAllowChunking(false);
        conduit.setClient(policy);

        // ── SSL ───────────────────────────────────────────────────────────────
        if (sslEnabled) {
            configureSsl(conduit);
        }

        log.info("IFM CXF client ready → url={}, connectTimeout={}ms, receiveTimeout={}ms",
                endpointUrl, connectTimeoutMs, receiveTimeoutMs);

        return port;
    }

    private void configureSsl(HTTPConduit conduit) {
        // Uncomment for One-way SSL (server cert verification only):
        //
        // TLSClientParameters tlsParams = new TLSClientParameters();
        // KeyStore trustStore = KeyStore.getInstance("JKS");
        // trustStore.load(
        //     new FileInputStream(truststorePath),
        //     truststorePassword.toCharArray());
        // TrustManagerFactory tmf = TrustManagerFactory.getInstance(
        //     TrustManagerFactory.getDefaultAlgorithm());
        // tmf.init(trustStore);
        // tlsParams.setTrustManagers(tmf.getTrustManagers());
        // tlsParams.setDisableCNCheck(false);  // Always false in prod
        // conduit.setTlsClientParameters(tlsParams);

        // For Two-way SSL (mTLS), also add KeyManagers from your client keystore.
        // See: org.apache.cxf.configuration.security.TLSClientParameters

        log.info("IFM SSL configured (stub — add keystore/truststore paths)");
    }
}
