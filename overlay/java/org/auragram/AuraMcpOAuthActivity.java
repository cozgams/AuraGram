package org.auragram;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Translucent callback Activity handling auragram://mcp-oauth?code=...&state=... redirects
 * after the user signs into an OAuth 2.1 + PKCE remote MCP connector in their mobile browser.
 */
public class AuraMcpOAuthActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        Uri data = intent != null ? intent.getData() : null;
        if (data == null || !"auragram".equals(data.getScheme()) || !"mcp-oauth".equals(data.getHost())) {
            finish();
            return;
        }
        Toast.makeText(getApplicationContext(), "Completing MCP OAuth connection...", Toast.LENGTH_SHORT).show();
        AuraMcpClient.handleOAuthCallbackAsync(getApplicationContext(), data, (ok, message, server) ->
                Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show());
        finish();
    }
}
