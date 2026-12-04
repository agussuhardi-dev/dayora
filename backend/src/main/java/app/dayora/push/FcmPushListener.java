package app.dayora.push;

import app.dayora.habit.HabitReminders;
import app.dayora.habit.HabitGoalAlarms;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.AndroidConfig;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.Notification;
import com.google.firebase.messaging.WebpushConfig;
import com.google.api.client.http.javanet.NetHttpTransport;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class FcmPushListener {
  private static final Logger log=LoggerFactory.getLogger(FcmPushListener.class);
  private record Token(String key,String value,String platform) {}
  private final JdbcTemplate jdbc;
  private final ThreadPoolExecutor executor=new ThreadPoolExecutor(1,2,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(256),r->{var t=new Thread(r,"dayora-fcm");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
  private final FirebaseMessaging messaging;
  private final PushTokenController.Config webConfig;
  private String reason="ready";
  public boolean enabled(){return messaging!=null;}
  public String reason(){return reason;}
  public PushTokenController.Config webConfig(){return webConfig;}
  public FcmPushListener(JdbcTemplate jdbc,@Value("${dayora.fcm.project-id:}") String project,@Value("${dayora.fcm.web.api-key:}") String apiKey,@Value("${dayora.fcm.web.auth-domain:}") String authDomain,@Value("${dayora.fcm.web.messaging-sender-id:}") String sender,@Value("${dayora.fcm.web.app-id:}") String appId,@Value("${dayora.fcm.web.vapid-key:}") String vapid) { this.jdbc=jdbc; webConfig=new PushTokenController.Config(apiKey,authDomain,project,sender,appId,vapid); messaging=initialize(project); }
  private FirebaseMessaging initialize(String project) {
    if(project.isBlank()){reason="project-id-missing";log.info("FCM disabled: FIREBASE_PROJECT_ID is not configured");return null;}
    try { var app=FirebaseApp.initializeApp(FirebaseOptions.builder().setCredentials(GoogleCredentials.getApplicationDefault()).setProjectId(project).setHttpTransport(new NetHttpTransport()).build(),"dayora"); log.info("FCM enabled for project {}",project); return FirebaseMessaging.getInstance(app); }
    catch(Exception e){reason="credentials-or-initialization-failed";log.warn("FCM disabled: credentials or initialization failed ({})",e.getClass().getSimpleName());return null;}
  }
  @TransactionalEventListener(phase=TransactionPhase.AFTER_COMMIT)
  public void changed(AccountEvents.Committed event) { if(messaging==null)return; try{executor.execute(()->send(event));}catch(RejectedExecutionException e){log.warn("FCM queue full; invalidation dropped for owner {}",event.owner());} }
  @TransactionalEventListener(phase=TransactionPhase.AFTER_COMMIT)
  public void habitDue(HabitReminders.Due event) {
    if (messaging==null) return;
    try {
      executor.execute(() -> sendReminder(event));
    } catch (RejectedExecutionException e) {
      log.warn("FCM queue full; habit reminder dropped for owner {}",event.ownerId());
    }
  }
  @TransactionalEventListener(phase=TransactionPhase.AFTER_COMMIT)
  public void habitGoalReached(HabitGoalAlarms.Due event) {
    if (messaging == null) return;
    try {
      executor.execute(() -> {
        for (var token : tokens(event.ownerId())) {
          if (!"ANDROID".equals(token.platform())) continue;
          var message = Message.builder().setToken(token.value()).putData("type", "habit_goal_reached")
              .putData("timerId", event.timerId().toString()).putData("habitName", event.habitName())
              .setAndroidConfig(AndroidConfig.builder().setPriority(AndroidConfig.Priority.HIGH)
                  .setTtl(Duration.ofMinutes(5).toMillis()).build());
          deliver(token, event.ownerId(), "habit_goal_reached", message);
        }
      });
    } catch (RejectedExecutionException e) {
      log.warn("FCM queue full; habit goal alarm dropped for owner {}", event.ownerId());
    }
  }
  @TransactionalEventListener(phase=TransactionPhase.AFTER_COMMIT)
  public void sessionRevoked(PushTokenService.SessionRevoked event) {
    if (messaging == null) return;
    try {
      executor.execute(() -> {
        for (var target : event.targets()) {
          try {
            var message = Message.builder().setToken(target.token()).putData("type", "session_revoked")
                .putData("sessionKey", event.publicSessionId())
                .setAndroidConfig(AndroidConfig.builder().setTtl(Duration.ofMinutes(5).toMillis()).build())
                .setWebpushConfig(WebpushConfig.builder().putHeader("TTL","300").build()).build();
            messaging.send(message);
          } catch (FirebaseMessagingException e) {
            log.debug("Session revocation hint could not be delivered ({})",e.getMessagingErrorCode());
          }
        }
      });
    } catch (RejectedExecutionException e) {
      log.debug("FCM queue full; session revocation hint could not be queued");
    }
  }
  private List<Token> tokens(UUID owner) {
    return jdbc.query("select token_key,token,platform from push_device_token where owner_id=?",
        (rs,n)->new Token(rs.getString(1),rs.getString(2),rs.getString(3)),owner);
  }
  private void sendReminder(HabitReminders.Due event) {
    for (var token : tokens(event.ownerId())) {
      String title = "Dayora";
      String body = "It’s time for your habit. Open Habit Counter to begin.";
      var message = Message.builder().setToken(token.value()).putData("type","habit_reminder")
          .putData("habitId",event.habitId().toString()).putData("date",event.date().toString())
          .putData("title",title).putData("body",body);
      if ("WEB".equals(token.platform())) {
        message.setWebpushConfig(WebpushConfig.builder().putHeader("TTL","900").build())
            .setNotification(Notification.builder().setTitle(title).setBody(body).build());
      } else {
        message.setAndroidConfig(AndroidConfig.builder().setPriority(AndroidConfig.Priority.HIGH)
            .setTtl(Duration.ofMinutes(15).toMillis()).build());
      }
      deliver(token,event.ownerId(),"habit_reminder",message);
    }
  }
  private void send(AccountEvents.Committed event) {
    List<Token> tokens=tokens(event.owner());
    String type=event.phase()!=null?"pomodoro_phase_changed":event.focus()?"focus_invalidated":"sync_invalidated";
    log.info("FCM dispatch: type={}, cursor={}, targets={}, adminSdk={}, java={}",type,event.cursor(),tokens.size(),FirebaseMessaging.class.getPackage().getImplementationVersion(),Runtime.version());
    for(var token:tokens){
      var builder=Message.builder().setToken(token.value()).putData("type",type).putData("cursor",Long.toString(event.cursor()));
      if(event.phase()!=null)builder.putData("sessionId",event.sessionId().toString()).putData("phase",event.phase()).putData("startedAt",event.startedAt().toString()).putData("durationSeconds",Long.toString(event.durationSeconds())).putData("completedFocusCount",Integer.toString(event.completedFocusCount()));
      if("WEB".equals(token.platform())) builder.setWebpushConfig(WebpushConfig.builder().putData("title","Dayora").putData("body","Your Dayora data changed. Open to refresh.").putData("tag","dayora-sync").putData("url","/").build());
      else builder.setAndroidConfig(AndroidConfig.builder().setPriority(event.focus()?AndroidConfig.Priority.HIGH:AndroidConfig.Priority.NORMAL).build());
      deliver(token,event.owner(),type,builder);
    }
  }
  private void deliver(Token token, UUID owner, String type, Message.Builder message) {
    try {
      String messageId=messaging.send(message.build());
      log.info("FCM accepted: type={}, platform={}, messageId={}",type,token.platform(),messageId);
    }catch(FirebaseMessagingException e){if(e.getMessagingErrorCode()==MessagingErrorCode.UNREGISTERED)jdbc.update("delete from push_device_token where token_key=? and owner_id=?",token.key(),owner);else log.warn("FCM send failed for owner {}: {}",owner,e.getMessagingErrorCode());}
    catch(RuntimeException e){log.warn("FCM send failed for owner {}: {}",owner,e.getClass().getSimpleName());}
  }
  @PreDestroy void stop(){executor.shutdown();}
}
