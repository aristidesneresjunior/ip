package com.scannerrede;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Agente em segundo plano: varre a rede atual a cada 4 minutos e envia ao painel. */
public class ScanService extends Service {
    public static final String ACAO_PARAR = "parar";
    public static volatile boolean ativo = false;
    private static final String CANAL = "scanner";
    private static final long INTERVALO_MS = 4 * 60 * 1000L;
    private volatile boolean rodando = false;
    private Thread fio;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACAO_PARAR.equals(intent.getAction())) {
            rodando = false;
            ativo = false;
            if (fio != null) fio.interrupt();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (fio == null) {
            NotificationChannel c = new NotificationChannel(CANAL, "Scanner de Rede", NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(c);
            Notification n = notificacao("Iniciando agente...");
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else startForeground(1, n);
            rodando = true;
            ativo = true;
            fio = new Thread(this::laco);
            fio.start();
        }
        return START_STICKY;
    }

    private Notification notificacao(String texto) {
        PendingIntent parar = PendingIntent.getService(this, 0,
                new Intent(this, ScanService.class).setAction(ACAO_PARAR),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CANAL)
                .setContentTitle("Scanner de Rede")
                .setContentText(texto)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Parar", parar)
                .build();
    }

    private void atualizar(String texto) {
        getSystemService(NotificationManager.class).notify(1, notificacao(texto));
    }

    private void laco() {
        SharedPreferences p = getSharedPreferences("scanner", MODE_PRIVATE);
        SimpleDateFormat hora = new SimpleDateFormat("HH:mm", Locale.getDefault());
        while (rodando) {
            try {
                String url = p.getString("url", ""), senha = p.getString("senha", "");
                VarreduraRede.Resultado r = VarreduraRede.escanear(this, null);
                if (r == null) {
                    atualizar("Sem Wi-Fi. Aguardando uma rede...");
                } else {
                    String t = r.linhas.size() + " online · " + r.rede;
                    if (!url.isEmpty()) {
                        try {
                            VarreduraRede.enviar(url, senha, r.rede, r.linhas, r.internet);
                            t += " · enviado " + hora.format(new Date());
                        } catch (Exception e) {
                            t += " · falha ao enviar: " + e.getMessage();
                        }
                    }
                    atualizar(t);
                }
            } catch (Exception e) {
                if (!rodando) break;
                atualizar("Erro: " + e.getMessage());
            }
            try { Thread.sleep(INTERVALO_MS); } catch (InterruptedException e) { break; }
        }
    }

    @Override
    public void onDestroy() {
        rodando = false;
        ativo = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
