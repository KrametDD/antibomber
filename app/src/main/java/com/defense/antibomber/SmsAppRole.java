package com.defense.antibomber;

import android.app.role.RoleManager;
import android.content.Context;
import android.os.Build;
import android.provider.Telephony;

public final class SmsAppRole {
    private SmsAppRole() { }

    public static boolean isHeld(Context context) {
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager roles = context.getSystemService(RoleManager.class);
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_SMS)) {
                return roles.isRoleHeld(RoleManager.ROLE_SMS);
            }
        }
        return context.getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(context));
    }
}
