package com.gagyebu.app;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** 인터넷이 돌아오면 못 보낸 알림을 다시 보낸다 */
public class RetryJob extends JobService {
  @Override public boolean onStartJob(JobParameters params) {
    Relay.IO.execute(() -> jobFinished(params, !Relay.flush(getApplicationContext())));
    return true;
  }
  @Override public boolean onStopJob(JobParameters params) { return true; }
}
