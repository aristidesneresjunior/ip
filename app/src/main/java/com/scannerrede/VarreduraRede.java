package com.scannerrede;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Varredura da rede atual e envio ao painel (usada pelo app e pelo servico em segundo plano). */
public class VarreduraRede {
    public static class Resultado {
        public String rede, meuIp = "", gateway = "", publico = "";
        public JSONObject internet;
        public final List<String[]> linhas = new ArrayList<>();
    }

    public interface Progresso { void pct(int p); }

    private static final int[] PORTAS = {80, 443, 53, 22, 445, 8080, 62078, 5555};

    /** Retorna null quando nao ha rede Wi-Fi/IPv4 ativa. */
    public static Resultado escanear(Context ctx, Progresso prog) throws Exception {
        int[] rede = redeLocal(ctx);
        if (rede == null) return null;
        int meu = rede[0], prefixo = Math.max(rede[1], 24);
        int mascara = -1 << (32 - prefixo);
        int base = meu & mascara, fim = base | ~mascara;
        Resultado r = new Resultado();
        r.rede = "Rede " + ipTexto(base) + "/" + prefixo;

        ExecutorService pool = Executors.newFixedThreadPool(64);
        try {
            List<Future<Boolean>> fs = new ArrayList<>();
            List<String> ips = new ArrayList<>();
            for (int i = base + 1; i < fim; i++) {
                final String ip = ipTexto(i);
                ips.add(ip);
                fs.add(pool.submit(() -> vivo(ip)));
            }
            List<String> vivos = new ArrayList<>();
            for (int i = 0; i < fs.size(); i++) {
                if (fs.get(i).get()) vivos.add(ips.get(i));
                if (prog != null && i % 16 == 0) prog.pct(i * 100 / fs.size());
            }
            String meuIp = ipTexto(meu);
            if (!vivos.contains(meuIp)) vivos.add(meuIp);
            String gw = gateway(ctx);
            if (!gw.isEmpty() && !vivos.contains(gw)) vivos.add(gw);
            r.meuIp = meuIp;
            r.gateway = gw;

            List<Future<String>> ns = new ArrayList<>();
            for (String ip : vivos) ns.add(pool.submit(() -> InetAddress.getByName(ip).getCanonicalHostName()));
            for (int i = 0; i < vivos.size(); i++) {
                String ip = vivos.get(i), nome = "";
                try { nome = ns.get(i).get(2, TimeUnit.SECONDS); } catch (Exception e) { ns.get(i).cancel(true); }
                if (nome.equals(ip)) nome = "";
                boolean eu = ip.equals(meuIp), ehGw = ip.equals(r.gateway);
                if (eu) nome = "Este celular"; else if (ehGw && nome.isEmpty()) nome = "Roteador";
                r.linhas.add(new String[]{ip, nome, "-", eu ? "Este computador" : ehGw ? "Roteador/Gateway" : "Ativo", "", ""});
            }
        } finally {
            pool.shutdownNow();
        }
        r.internet = internet();
        if (r.internet != null) r.publico = r.internet.optString("ip", "");
        return r;
    }

    private static String gateway(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network n = cm.getActiveNetwork();
        if (n == null) return "";
        LinkProperties lp = cm.getLinkProperties(n);
        if (lp == null) return "";
        for (RouteInfo ri : lp.getRoutes()) {
            if (ri.isDefaultRoute() && ri.getGateway() instanceof Inet4Address) return ri.getGateway().getHostAddress();
        }
        return "";
    }

    /** IP publico e provedor da rede atual (null se nao conseguir). */
    public static JSONObject internet() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL("https://ipinfo.io/json").openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", "scanner-rede/android");
            if (c.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                String linha;
                while ((linha = br.readLine()) != null) sb.append(linha);
            }
            JSONObject j = new JSONObject(sb.toString());
            JSONObject o = new JSONObject();
            o.put("ip", j.optString("ip"));
            o.put("cidade", j.optString("city"));
            o.put("regiao", j.optString("region"));
            o.put("pais", j.optString("country"));
            o.put("provedor", j.optString("org"));
            return o;
        } catch (Exception e) {
            return null;
        }
    }

    private static int[] redeLocal(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network n = cm.getActiveNetwork();
        if (n == null) return null;
        LinkProperties lp = cm.getLinkProperties(n);
        if (lp == null) return null;
        for (LinkAddress la : lp.getLinkAddresses()) {
            InetAddress a = la.getAddress();
            if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                byte[] x = a.getAddress();
                int ip = ((x[0] & 255) << 24) | ((x[1] & 255) << 16) | ((x[2] & 255) << 8) | (x[3] & 255);
                return new int[]{ip, la.getPrefixLength()};
            }
        }
        return null;
    }

    private static String ipTexto(int i) {
        return ((i >>> 24) & 255) + "." + ((i >>> 16) & 255) + "." + ((i >>> 8) & 255) + "." + (i & 255);
    }

    private static boolean vivo(String ip) {
        try { if (InetAddress.getByName(ip).isReachable(700)) return true; } catch (Exception ignorado) { }
        for (int p : PORTAS) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(ip, p), 250);
                return true;
            } catch (ConnectException e) {
                String m = e.getMessage();
                if (m != null && m.toLowerCase().contains("refused")) return true;
            } catch (Exception ignorado) { }
        }
        return false;
    }

    private static String codificar(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("%21", "!").replace("%27", "'")
                .replace("%28", "(").replace("%29", ")").replace("%7E", "~");
    }

    public static void enviar(String base, String senha, String rede, List<String[]> linhas, JSONObject internet) throws Exception {
        JSONArray ap = new JSONArray();
        for (String[] l : linhas) { JSONArray j = new JSONArray(); for (String c : l) j.put(c); ap.put(j); }
        JSONObject corpo = new JSONObject();
        corpo.put("aparelhos", ap);
        corpo.put("rede", rede);
        if (internet != null) corpo.put("internet", internet);
        HttpURLConnection c = (HttpURLConnection) new URL(base.replaceAll("/+$", "") + "/api/scan").openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Authorization", "Bearer " + codificar(senha));
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("User-Agent", "scanner-rede/android");
        try (OutputStream o = c.getOutputStream()) { o.write(corpo.toString().getBytes("UTF-8")); }
        int codigo = c.getResponseCode();
        if (codigo == 401) throw new Exception("senha incorreta");
        if (codigo != 200) throw new Exception("HTTP " + codigo);
    }
}
