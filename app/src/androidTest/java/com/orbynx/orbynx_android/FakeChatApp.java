package com.orbynx.orbynx_android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.ArrayList;
import java.util.List;

/**
 * Another app, for the tests: a chat that can be answered. It has its own
 * process, where Kotlin's library is missing, so it is written in Java.
 */
public class FakeChatApp extends BroadcastReceiver {
    static final String POST = "post", REPLY = "reply", READ = "read", CANCEL = "cancel";
    static final String TEXT = "text", KIND = "kind";
    private static final List<Notification.MessagingStyle.Message> messages = new ArrayList<>();

    @Override
    public void onReceive(Context context, Intent intent) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("chat", "Chat", NotificationManager.IMPORTANCE_DEFAULT));
        Person maya = new Person.Builder().setName("Maya").build();
        switch (String.valueOf(intent.getAction())) {
            case POST:
                String text = intent.getStringExtra(TEXT);
                if (intent.hasExtra(KIND)) {
                    postOther(context, manager, intent.getStringExtra(KIND), text);
                    return;
                }
                messages.add(new Notification.MessagingStyle.Message(text, System.currentTimeMillis(), maya));
                break;
            case REPLY:
                CharSequence answer = RemoteInput.getResultsFromIntent(intent).getCharSequence("answer");
                messages.add(new Notification.MessagingStyle.Message(answer, System.currentTimeMillis(), (Person) null));
                break;
            default:
                messages.clear();
                manager.cancelAll();
                return;
        }
        Notification.MessagingStyle style = new Notification.MessagingStyle(new Person.Builder().setName("Me").build());
        for (Notification.MessagingStyle.Message message : messages) style.addMessage(message);
        PendingIntent open = PendingIntent.getActivity(context, 9, new Intent(Intent.ACTION_MAIN).setPackage(context.getPackageName()), PendingIntent.FLAG_IMMUTABLE);
        RemoteInput input = new RemoteInput.Builder("answer").setLabel("Reply").setChoices(new CharSequence[] {"Yes", "On my way"}).build();
        manager.notify(1, new Notification.Builder(context, "chat")
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setStyle(style)
                .addAction(new Notification.Action.Builder(null, "Open", open).build())
                .addAction(new Notification.Action.Builder(null, "Mark as read", press(context, READ)).build())
                .addAction(new Notification.Action.Builder(null, "Reply", press(context, REPLY)).addRemoteInput(input).build())
                .build());
    }

    /** The kinds that Macs must not get, and a plain one. */
    private void postOther(Context context, NotificationManager manager, String kind, String text) {
        Notification.Builder builder = new Notification.Builder(context, "chat")
                .setSmallIcon(android.R.drawable.sym_action_chat).setContentTitle(kind).setContentText(text);
        if (kind.equals("ongoing")) builder.setOngoing(true);
        if (kind.equals("local")) builder.setLocalOnly(true);
        if (kind.equals("empty")) builder.setContentTitle(null).setContentText(null);
        manager.notify(kind.hashCode(), builder.build());
    }

    private PendingIntent press(Context context, String action) {
        return PendingIntent.getBroadcast(context, 0, new Intent(context, FakeChatApp.class).setAction(action), PendingIntent.FLAG_MUTABLE);
    }
}
