package com.abhijeet17o.runcoach;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(CoachPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
