package com.scannerrede;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayList<String> itens = new ArrayList<>();
    private ArrayAdapter<String> adaptador;
    private TextView resumo;
    private Button botao, agente;
    private EditText campoUrl, campoSenha;
    private CheckBox caixaEnviar;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        prefs = getSharedPreferences("scanner", MODE_PRIVATE);
        resumo = findViewById(R.id.resumo);
        botao = findViewById(R.id.botao);
        agente = findViewById(R.id.agente);
        campoUrl = findViewById(R.id.url);
        campoSenha = findViewById(R.id.senha);
        caixaEnviar = findViewById(R.id.enviar);
        ListView lista = findViewById(R.id.lista);
        adaptador = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, itens);
        lista.setAdapter(adaptador);
        campoUrl.setText(prefs.getString("url", ""));
        campoSenha.setText(prefs.getString("senha", ""));
        caixaEnviar.setChecked(prefs.getBoolean("enviar", false));
        botao.setOnClickListener(v -> escanear());
        agente.setOnClickListener(v -> alternarAgente());
    }

    @Override
    protected void onResume() {
        super.onResume();
        atualizarBotaoAgente();
    }

    private void atualizarBotaoAgente() {
        agente.setText(ScanService.ativo ? "Parar agente em segundo plano" : "Iniciar agente em segundo plano");
    }

    private void status(String t) { ui.post(() -> resumo.setText(t)); }

    private void salvar() {
        prefs.edit().putString("url", campoUrl.getText().toString().trim())
                .putString("senha", campoSenha.getText().toString())
                .putBoolean("enviar", caixaEnviar.isChecked()).apply();
    }

    private void alternarAgente() {
        salvar();
        if (ScanService.ativo) {
            startService(new Intent(this, ScanService.class).setAction(ScanService.ACAO_PARAR));
            resumo.setText("Agente parado.");
        } else {
            if (campoUrl.getText().toString().trim().isEmpty()) {
                resumo.setText("Preencha o endereço e a senha do painel antes de iniciar o agente.");
                return;
            }
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
            startForegroundService(new Intent(this, ScanService.class));
            resumo.setText("Agente iniciado. Veja o status na notificação.");
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
                } catch (Exception ignorado) { }
            }
        }
        ui.postDelayed(this::atualizarBotaoAgente, 600);
    }

    private void escanear() {
        salvar();
        final String url = campoUrl.getText().toString().trim();
        final String senha = campoSenha.getText().toString();
        final boolean enviar = caixaEnviar.isChecked() && !url.isEmpty();
        botao.setEnabled(false);
        itens.clear();
        adaptador.notifyDataSetChanged();
        status("Varrendo a rede...");
        new Thread(() -> {
            try {
                VarreduraRede.Resultado r = VarreduraRede.escanear(this, p -> status("Varrendo... " + p + "%"));
                if (r == null) { status("Sem Wi-Fi. Conecte-se a uma rede."); return; }
                final List<String> mostrar = new ArrayList<>();
                for (String[] l : r.linhas) mostrar.add(l[0] + (l[1].isEmpty() ? "" : "  ·  " + l[1]));
                String msg = r.linhas.size() + " online · " + r.rede + "\nSeu IP: " + r.meuIp
                        + (r.gateway.isEmpty() ? "" : " · Gateway: " + r.gateway)
                        + (r.publico.isEmpty() ? "" : " · IP público: " + r.publico);
                if (enviar) {
                    try { VarreduraRede.enviar(url, senha, r.rede, r.linhas, r.internet); msg += " · enviado ao painel"; }
                    catch (Exception e) { msg += " · falha ao enviar: " + e.getMessage(); }
                }
                final String fmsg = msg;
                ui.post(() -> { itens.addAll(mostrar); adaptador.notifyDataSetChanged(); resumo.setText(fmsg); });
            } catch (Exception e) {
                status("Erro: " + e.getMessage());
            } finally {
                ui.post(() -> botao.setEnabled(true));
            }
        }).start();
    }
}
