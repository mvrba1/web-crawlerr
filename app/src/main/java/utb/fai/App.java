package utb.fai;

import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class App {

    private static final ConcurrentHashMap<URI, Boolean> visited = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<URIinfo> queue = new ConcurrentLinkedQueue<>();
    private static final ConcurrentHashMap<String, Integer> wordFreq = new ConcurrentHashMap<>();

    private static final Pattern metaCharsetPattern =
            Pattern.compile("charset=([A-Za-z0-9\\-]+)", Pattern.CASE_INSENSITIVE);

    public static void main(String[] args) {

        if (args.length < 1) {
            System.err.println("Missing parameter - start URL");
            return;
        }

        int maxDepth = (args.length >= 2) ? Integer.parseInt(args[1]) : 2;
        int debugDepth = (args.length >= 3) ? Integer.parseInt(args[2]) : -1;

        try {
            URI start = new URI(args[0]);
            queue.add(new URIinfo(start, 0));
            visited.put(start, true);
        } catch (Exception e) {
            System.err.println("Invalid URL");
            return;
        }

        ExecutorService executor = Executors.newFixedThreadPool(
                Runtime.getRuntime().availableProcessors()
        );

        List<Future<?>> futures = new ArrayList<>();

        while (!queue.isEmpty()) {
            URIinfo info = queue.poll();
            if (info == null) continue;

            futures.add(
                executor.submit(() ->
                    processPage(info, maxDepth, debugDepth))
            );
        }

        executor.shutdown();

        try {
            executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
        } catch (InterruptedException ignored) {}

        printTop20Words();
    }

    private static void processPage(URIinfo info, int maxDepth, int debugDepth) {
        URI uri = info.uri;

        if (debugDepth >= 0 && info.depth <= debugDepth) {
            System.err.println("Analyzing " + uri);
        }

        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(uri.toString()).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(8000);

            String contentType = conn.getContentType();
            Charset charset = extractCharset(contentType);

            InputStream is = conn.getInputStream();
            if (charset == null) {
                charset = detectMetaCharset(is);
                is.close();
                conn = (HttpURLConnection) new URL(uri.toString()).openConnection();
                is = conn.getInputStream();
            }

            BufferedReader reader = new BufferedReader(new InputStreamReader(is, charset));

            ParserDelegator delegator = new ParserDelegator();
            delegator.parse(reader, new Parser(uri, info.depth, maxDepth), true);

            reader.close();
        } catch (Exception ignored) {}
    }

    private static Charset extractCharset(String contentType) {
        if (contentType == null) return null;
        Matcher m = metaCharsetPattern.matcher(contentType);
        return m.find() ? Charset.forName(m.group(1)) : null;
    }

    private static Charset detectMetaCharset(InputStream is) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(is));
        String line;
        while ((line = r.readLine()) != null) {
            Matcher m = metaCharsetPattern.matcher(line);
            if (m.find()) {
                return Charset.forName(m.group(1));
            }
        }
        return Charset.defaultCharset();
    }

    private static void printTop20Words() {
        wordFreq.entrySet()
                .stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .limit(20)
                .forEach(e -> System.out.println(e.getKey() + ";" + e.getValue()));
    }

    private static class Parser extends HTMLEditorKit.ParserCallback {

        private final URI pageURI;
        private final int depth;
        private final int maxDepth;

        Parser(URI uri, int depth, int maxDepth) {
            this.pageURI = uri;
            this.depth = depth;
            this.maxDepth = maxDepth;
        }

        @Override
        public void handleText(char[] data, int pos) {
            String[] words = new String(data).toLowerCase().split("[^a-zA-Z]+");
            for (String w : words) {
                if (w.isEmpty()) continue;
                wordFreq.merge(w, 1, Integer::sum);
            }
        }

        @Override
        public void handleStartTag(HTML.Tag tag, MutableAttributeSet attrSet, int pos) {
            if (tag == HTML.Tag.A) {
                Object href = attrSet.getAttribute(HTML.Attribute.HREF);
                if (href != null) {
                    try {
                        URI newUri = pageURI.resolve(href.toString());
                        if (!visited.containsKey(newUri) && depth < maxDepth) {
                            visited.put(newUri, true);
                            queue.add(new URIinfo(newUri, depth + 1));
                        }
                    } catch (Exception ignored) {}
                }
            }
        }
    }
}
