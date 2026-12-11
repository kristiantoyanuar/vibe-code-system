package dev.superengineer.platform;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletMapping;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.MappingMatch;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * One request into a service's servlet without a network or a servlet container: the servlet is given a request and a
 * response made here. The backend has no spring-test, and a new library means rebuilding the box, so this is a small
 * stand-in with only what Spring MVC reads. It does not run the application's sign-in: the caller sets the user
 * ({@link ServiceSignIn#actAs}).
 */
final class TestRequests {

    record Answer(int status, String body, String contentType) {}

    private TestRequests() {}

    /** @param address starts with /api/s/, may have a query string */
    static Answer call(ServiceHost host, ServiceHost.Running running, ServletContext context, String method,
            String address, byte[] body) {
        if (!address.startsWith(ServiceHost.ROOT + "/")) {
            throw new IllegalArgumentException("the address must start with " + ServiceHost.ROOT + "/, such as "
                    + ServiceHost.ROOT + "/" + running.name + "/ping");
        }
        int mark = address.indexOf('?');
        String path = mark < 0 ? address : address.substring(0, mark);
        String query = mark < 0 ? null : address.substring(mark + 1);
        Request request = new Request(method.toUpperCase(Locale.ROOT), path, query, body, context);
        Response response = new Response();
        try {
            host.dispatch(running, request.proxy(), response.proxy());
        } catch (RuntimeException e) {
            // What a servlet container does with an error nobody handled.
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            while (cause.getCause() != null && cause.getCause() != cause) {
                cause = cause.getCause();
            }
            response.status = 500;
            response.out.reset();
            response.message = cause.getMessage();
            response.writeError();
        }
        if (response.writer != null) {
            response.writer.flush();
        }
        return new Answer(response.status, response.out.toString(StandardCharsets.UTF_8), response.contentType);
    }

    private static Object defaultOf(Method method) {
        Class<?> type = method.getReturnType();
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        return null;
    }

    private static final class Request implements InvocationHandler {
        final String method;
        final String path;
        final String query;
        final byte[] body;
        final ServletContext context;
        final Map<String, Object> attributes = new LinkedHashMap<>();
        final Map<String, String[]> parameters = new LinkedHashMap<>();
        final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

        Request(String method, String path, String query, byte[] body, ServletContext context) {
            this.method = method;
            this.path = path;
            this.query = query;
            this.body = body == null ? new byte[0] : body;
            this.context = context;
            headers.put("Accept", "application/json");
            if (body != null) {
                headers.put("Content-Type", "application/json");
                headers.put("Content-Length", String.valueOf(body.length));
            }
            if (query != null && !query.isEmpty()) {
                for (String pair : query.split("&")) {
                    int equals = pair.indexOf('=');
                    String key = decode(equals < 0 ? pair : pair.substring(0, equals));
                    String value = equals < 0 ? "" : decode(pair.substring(equals + 1));
                    String[] before = parameters.get(key);
                    if (before == null) {
                        parameters.put(key, new String[] {value});
                    } else {
                        String[] more = java.util.Arrays.copyOf(before, before.length + 1);
                        more[before.length] = value;
                        parameters.put(key, more);
                    }
                }
            }
        }

        HttpServletRequest proxy() {
            return (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {HttpServletRequest.class}, this);
        }

        private static String decode(String text) {
            return URLDecoder.decode(text, StandardCharsets.UTF_8);
        }

        private String pathInfo() {
            return path.substring(ServiceHost.ROOT.length());
        }

        @Override
        @SuppressWarnings("unchecked")
        public Object invoke(Object proxy, Method called, Object[] args) {
            return switch (called.getName()) {
                case "getMethod" -> method;
                case "getRequestURI" -> path;
                case "getRequestURL" -> new StringBuffer("http://localhost" + path);
                case "getContextPath" -> "";
                case "getServletPath" -> ServiceHost.ROOT;
                case "getPathInfo" -> pathInfo();
                case "getQueryString" -> query;
                case "getProtocol" -> "HTTP/1.1";
                case "getScheme" -> "http";
                case "getServerName", "getLocalName", "getRemoteHost" -> "localhost";
                case "getServerPort", "getLocalPort" -> 80;
                case "getRemoteAddr", "getLocalAddr" -> "127.0.0.1";
                case "getContentType" -> headers.get("Content-Type");
                case "getContentLength" -> body.length;
                case "getContentLengthLong" -> (long) body.length;
                case "getCharacterEncoding" -> "UTF-8";
                case "getHeader" -> headers.get((String) args[0]);
                case "getHeaders" -> headers.containsKey((String) args[0])
                        ? Collections.enumeration(List.of(headers.get((String) args[0]))) : Collections.emptyEnumeration();
                case "getHeaderNames" -> Collections.enumeration(new ArrayList<>(headers.keySet()));
                case "getIntHeader", "getDateHeader" -> -1;
                case "getParameter" -> parameters.containsKey((String) args[0]) ? parameters.get((String) args[0])[0] : null;
                case "getParameterValues" -> parameters.get((String) args[0]);
                case "getParameterMap" -> Collections.unmodifiableMap(parameters);
                case "getParameterNames" -> Collections.enumeration(parameters.keySet());
                case "getAttribute" -> attributes.get((String) args[0]);
                case "setAttribute" -> {
                    if (args[1] == null) {
                        attributes.remove((String) args[0]);
                    } else {
                        attributes.put((String) args[0], args[1]);
                    }
                    yield null;
                }
                case "removeAttribute" -> attributes.remove((String) args[0]);
                case "getAttributeNames" -> Collections.enumeration(new ArrayList<>(attributes.keySet()));
                case "getInputStream" -> input();
                case "getReader" -> new BufferedReader(new InputStreamReader(new ByteArrayInputStream(body),
                        StandardCharsets.UTF_8));
                case "getLocale" -> Locale.ENGLISH;
                case "getLocales" -> Collections.enumeration(List.of(Locale.ENGLISH));
                case "getDispatcherType" -> DispatcherType.REQUEST;
                case "getServletContext" -> context;
                case "getHttpServletMapping" -> mapping();
                case "getRequestId", "getProtocolRequestId" -> "test";
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> method + " " + path;
                default -> defaultOf(called);
            };
        }

        private ServletInputStream input() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }
            };
        }

        private HttpServletMapping mapping() {
            String info = pathInfo();
            return new HttpServletMapping() {
                @Override
                public String getMatchValue() {
                    return info.startsWith("/") ? info.substring(1) : info;
                }

                @Override
                public String getPattern() {
                    return ServiceHost.ROOT + "/*";
                }

                @Override
                public String getServletName() {
                    return "serviceServlet";
                }

                @Override
                public MappingMatch getMappingMatch() {
                    return MappingMatch.PATH;
                }
            };
        }
    }

    private static final class Response implements InvocationHandler {
        int status = 200;
        String message;
        String contentType;
        String encoding = "UTF-8";
        boolean committed;
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        PrintWriter writer;

        HttpServletResponse proxy() {
            return (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {HttpServletResponse.class}, this);
        }

        /** What an error page would say, as the application's own error answer does. */
        void writeError() {
            if (out.size() == 0) {
                String text = "{\"status\":" + status + ",\"message\":" + quote(message == null ? "" : message) + "}";
                out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
                contentType = "application/json";
            }
            committed = true;
        }

        private static String quote(String text) {
            return new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(text).toString();
        }

        @Override
        public Object invoke(Object proxy, Method called, Object[] args) throws java.io.IOException {
            switch (called.getName()) {
                case "setStatus":
                    status = (Integer) args[0];
                    return null;
                case "getStatus":
                    return status;
                case "sendError":
                    status = (Integer) args[0];
                    message = args.length > 1 ? (String) args[1] : null;
                    out.reset();
                    writeError();
                    return null;
                case "sendRedirect":
                    status = 302;
                    headers.put("Location", new ArrayList<>(List.of((String) args[0])));
                    committed = true;
                    return null;
                case "setContentType":
                    contentType = (String) args[0];
                    return null;
                case "getContentType":
                    return contentType;
                case "setCharacterEncoding":
                    encoding = (String) args[0];
                    return null;
                case "getCharacterEncoding":
                    return encoding;
                case "setHeader":
                case "setDateHeader":
                case "setIntHeader":
                    headers.put((String) args[0], new ArrayList<>(List.of(String.valueOf(args[1]))));
                    return null;
                case "addHeader":
                case "addDateHeader":
                case "addIntHeader":
                    headers.computeIfAbsent((String) args[0], key -> new ArrayList<>()).add(String.valueOf(args[1]));
                    return null;
                case "containsHeader":
                    return headers.containsKey((String) args[0]);
                case "getHeader":
                    return headers.containsKey((String) args[0]) ? headers.get((String) args[0]).get(0) : null;
                case "getHeaders":
                    return headers.getOrDefault((String) args[0], List.of());
                case "getHeaderNames":
                    return new ArrayList<>(headers.keySet());
                case "getOutputStream":
                    return stream();
                case "getWriter":
                    if (writer == null) {
                        writer = new PrintWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), false);
                    }
                    return writer;
                case "flushBuffer":
                    if (writer != null) {
                        writer.flush();
                    }
                    committed = true;
                    return null;
                case "reset":
                case "resetBuffer":
                    if (writer != null) {
                        writer.flush();
                    }
                    out.reset();
                    return null;
                case "isCommitted":
                    return committed;
                case "getLocale":
                    return Locale.ENGLISH;
                case "encodeURL":
                case "encodeRedirectURL":
                    return args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return "test response " + status;
                default:
                    return defaultOf(called);
            }
        }

        private ServletOutputStream stream() {
            return new ServletOutputStream() {
                @Override
                public void write(int b) {
                    out.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) {
                    out.write(b, off, len);
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setWriteListener(WriteListener listener) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void flush() {
                    committed = true;
                }
            };
        }
    }
}
