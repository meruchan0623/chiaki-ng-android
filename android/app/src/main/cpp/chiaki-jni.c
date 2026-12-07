// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <jni.h>

#include <android/log.h>

#include <chiaki/common.h>
#include <chiaki/log.h>
#include <chiaki/session.h>
#include <chiaki/feedbacksender.h>
#include <chiaki/discoveryservice.h>
#include <chiaki/regist.h>
#include <chiaki/audiosender.h>
#include <chiaki/orientation.h>
#include <chiaki/packetstats.h>
#include <chiaki/remote/holepunch.h>
#include <chiaki/runtime_tuning.h>
#include <chiaki/time.h>
#include <chiaki/config.h>
#if CHIAKI_LIB_ENABLE_OPUS
#include <chiaki/opusdecoder.h>
#endif

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <linux/in.h>
#include <linux/in6.h>
#include <arpa/inet.h>

#include "video-decoder.h"
#include "audio-decoder.h"
#include "audio-output.h"
#include "thread-tuning.h"
#include "log.h"
#include "chiaki-jni.h"

static ChiakiLog global_log;
JavaVM *global_vm;

static pthread_key_t g_jni_env_key;
static pthread_once_t g_jni_key_once = PTHREAD_ONCE_INIT;
static jclass g_string_class = NULL;
static jmethodID g_string_ctor_bytes_charset = NULL;
static jstring g_utf8_charset = NULL;

static void jni_thread_detach_destructor(void *val)
{
	if(val && global_vm)
		(*global_vm)->DetachCurrentThread(global_vm);
}

static void jni_key_init(void)
{
	pthread_key_create(&g_jni_env_key, jni_thread_detach_destructor);
}

static void android_chiaki_thread_affinity_cb(ChiakiThreadName name, void *user)
{
	(void)user;
	if(name == CHIAKI_THREAD_NAME_TAKION)
		android_chiaki_tune_current_thread("chiaki-takion", -8, true);
	else if(name == CHIAKI_THREAD_NAME_FEEDBACK)
		android_chiaki_tune_current_thread("chiaki-feedback", -8, true);
	else
		android_chiaki_tune_current_thread("chiaki-worker", -4, false);
}

jobject jnistr_from_utf8(JNIEnv *env, const char *str)
{
	if(!str)
		return NULL;
	size_t len = strlen(str);
	if(g_string_class && g_string_ctor_bytes_charset && g_utf8_charset)
	{
		jbyteArray arr = E->NewByteArray(env, (jsize)len);
		if(!arr)
			return NULL;
		if(len > 0)
			E->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)str);
		jstring s = (jstring)E->NewObject(env, g_string_class, g_string_ctor_bytes_charset, arr, g_utf8_charset);
		E->DeleteLocalRef(env, arr);
		return s;
	}
	return E->NewStringUTF(env, str);
}

jobject jnistr_from_ascii(JNIEnv *env, const char *str)
{
	return jnistr_from_utf8(env, str);
}

static jbyteArray jnibytearray_create(JNIEnv *env, const uint8_t *buf, size_t buf_size)
{
	jbyteArray r = E->NewByteArray(env, buf_size);
	E->SetByteArrayRegion(env, r, 0, buf_size, (const jbyte *)buf);
	return r;
}

static jobject get_kotlin_global_object(JNIEnv *env, const char *id)
{
	size_t idlen = strlen(id);
	char *sig = malloc(idlen + 3);
	if(!sig)
		return NULL;
	sig[0] = 'L';
	memcpy(sig + 1, id, idlen);
	sig[1 + idlen] = ';';
	sig[1 + idlen + 1] = '\0';
	jclass cls = E->FindClass(env, id);
	jfieldID field_id = E->GetStaticFieldID(env, cls, "INSTANCE", sig);
	jobject r = E->GetStaticObjectField(env, cls, field_id);
	free(sig);
	return r;
}

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved)
{
	(void)reserved;
	global_vm = vm;
	pthread_once(&g_jni_key_once, jni_key_init);

	JNIEnv *env = NULL;
	if((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION) == JNI_OK && env)
	{
		jclass str_cls = E->FindClass(env, "java/lang/String");
		if(str_cls)
		{
			g_string_class = E->NewGlobalRef(env, str_cls);
			g_string_ctor_bytes_charset = E->GetMethodID(env, g_string_class, "<init>", "([BLjava/lang/String;)V");
			E->DeleteLocalRef(env, str_cls);
		}
		jstring utf8 = E->NewStringUTF(env, "UTF-8");
		if(utf8)
		{
			g_utf8_charset = E->NewGlobalRef(env, utf8);
			E->DeleteLocalRef(env, utf8);
		}
	}

	chiaki_thread_set_affinity_cb(android_chiaki_thread_affinity_cb, NULL);

	android_chiaki_file_log_init(&global_log, CHIAKI_LOG_ALL & ~CHIAKI_LOG_VERBOSE, NULL);
	CHIAKI_LOGI(&global_log, "Loading Chiaki Library");
	ChiakiErrorCode err = chiaki_lib_init();
	CHIAKI_LOGI(&global_log, "Chiaki Library Init Result: %s\n", chiaki_error_string(err));
	return JNI_VERSION;
}

JNIEnv *attach_thread_jni()
{
	pthread_once(&g_jni_key_once, jni_key_init);
	JNIEnv *env = NULL;
	int r = (*global_vm)->GetEnv(global_vm, (void **)&env, JNI_VERSION);
	if(r == JNI_OK)
		return env;

	if((*global_vm)->AttachCurrentThread(global_vm, &env, NULL) == 0)
	{
		pthread_setspecific(g_jni_env_key, env);
		return env;
	}

	CHIAKI_LOGE(&global_log, "Failed to get JNIEnv from JavaVM or attach");
	return NULL;
}

JNIEXPORT jstring JNICALL JNI_FCN(errorCodeToString)(JNIEnv *env, jobject obj, jint value)
{
	return E->NewStringUTF(env, chiaki_error_string((ChiakiErrorCode)value));
}

JNIEXPORT jstring JNICALL JNI_FCN(quitReasonToString)(JNIEnv *env, jobject obj, jint value)
{
	return E->NewStringUTF(env, chiaki_quit_reason_string((ChiakiQuitReason)value));
}

JNIEXPORT jboolean JNICALL JNI_FCN(quitReasonIsError)(JNIEnv *env, jobject obj, jint value)
{
	return chiaki_quit_reason_is_error(value);
}

JNIEXPORT jobject JNICALL JNI_FCN(videoProfilePreset)(JNIEnv *env, jobject obj, jint resolution_preset, jint fps_preset, jobject codec)
{
	ChiakiConnectVideoProfile profile = { 0 };
	chiaki_connect_video_profile_preset(&profile, (ChiakiVideoResolutionPreset)resolution_preset, (ChiakiVideoFPSPreset)fps_preset);
	jclass profile_class = E->FindClass(env, BASE_PACKAGE"/ConnectVideoProfile");
	jmethodID profile_ctor = E->GetMethodID(env, profile_class, "<init>", "(IIIIL"BASE_PACKAGE"/Codec;)V");
	return E->NewObject(env, profile_class, profile_ctor, profile.width, profile.height, profile.max_fps, profile.bitrate, codec);
}

typedef struct android_chiaki_session_t
{
	ChiakiSession session;
	ChiakiLog *log;
	jobject java_session;
	jclass java_session_class;
	jmethodID java_session_event_connected_meth;
	jmethodID java_session_event_login_pin_request_meth;
	jmethodID java_session_event_quit_meth;
	jmethodID java_session_event_rumble_meth;
	jmethodID java_session_event_keyboard_open_meth;
	jmethodID java_session_event_keyboard_text_change_meth;
	jmethodID java_session_event_keyboard_remote_close_meth;
	jmethodID java_session_event_trigger_effects_meth;
	jmethodID java_session_event_motion_reset_meth;
	jmethodID java_session_event_led_color_meth;
	jmethodID java_session_event_player_index_meth;
	jmethodID java_session_event_haptic_intensity_meth;
	jmethodID java_session_event_trigger_intensity_meth;
	jmethodID java_session_event_video_fec_failure_meth;
	jmethodID java_session_event_nickname_received_meth;
	jmethodID java_session_event_holepunch_meth;
	jmethodID java_session_event_cant_display_meth;
	jmethodID java_session_event_haptics_header_meth;
	jmethodID java_session_event_haptics_frame_meth;
	jfieldID java_controller_state_buttons;
	jfieldID java_controller_state_l2_state;
	jfieldID java_controller_state_r2_state;
	jfieldID java_controller_state_left_x;
	jfieldID java_controller_state_left_y;
	jfieldID java_controller_state_right_x;
	jfieldID java_controller_state_right_y;
	jfieldID java_controller_state_touches;
	jfieldID java_controller_state_gyro_x;
	jfieldID java_controller_state_gyro_y;
	jfieldID java_controller_state_gyro_z;
	jfieldID java_controller_state_accel_x;
	jfieldID java_controller_state_accel_y;
	jfieldID java_controller_state_accel_z;
	jfieldID java_controller_state_orient_x;
	jfieldID java_controller_state_orient_y;
	jfieldID java_controller_state_orient_z;
	jfieldID java_controller_state_orient_w;
	jfieldID java_controller_touch_x;
	jfieldID java_controller_touch_y;
	jfieldID java_controller_touch_id;

	AndroidChiakiVideoDecoder video_decoder;
	bool use_libopus;
#if CHIAKI_LIB_ENABLE_OPUS
	ChiakiOpusDecoder opus_decoder;
	uint32_t opus_channels;
#endif
	AndroidChiakiAudioDecoder audio_decoder;
	void *audio_output;
} AndroidChiakiSession;

#if CHIAKI_LIB_ENABLE_OPUS
static void opus_settings_adapter_cb(uint32_t channels, uint32_t rate, void *user)
{
	AndroidChiakiSession *session = user;
	if(!session) return;
	session->opus_channels = channels > 0 ? channels : 2;
	android_chiaki_audio_output_settings(channels, rate, session->audio_output);
}

static void opus_frame_adapter_cb(int16_t *buf, size_t samples_per_channel, void *user)
{
	AndroidChiakiSession *session = user;
	if(!session) return;
	uint32_t ch = session->opus_channels > 0 ? session->opus_channels : 2;
	android_chiaki_audio_output_frame(buf, samples_per_channel * (size_t)ch, session->audio_output);
}
#endif

static void android_chiaki_event_cb(ChiakiEvent *event, void *user)
{
	AndroidChiakiSession *session = user;

	JNIEnv *env = attach_thread_jni();
	if(!env)
		return;

	if(E->PushLocalFrame(env, 32) < 0)
		return;

	switch(event->type)
	{
		case CHIAKI_EVENT_CONNECTED:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_connected_meth);
			break;
		case CHIAKI_EVENT_LOGIN_PIN_REQUEST:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_login_pin_request_meth,
							  (jboolean)event->login_pin_request.pin_incorrect);
			break;
		case CHIAKI_EVENT_QUIT:
		{
			jstring reason_str_java = event->quit.reason_str ? (jstring)jnistr_from_utf8(env, event->quit.reason_str) : NULL;
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_quit_meth,
							  (jint)event->quit.reason,
							  reason_str_java);
			break;
		}
		case CHIAKI_EVENT_RUMBLE:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_rumble_meth,
							  (jint)event->rumble.left,
							  (jint)event->rumble.right);
			break;
		case CHIAKI_EVENT_KEYBOARD_OPEN:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_keyboard_open_meth);
			break;
		case CHIAKI_EVENT_KEYBOARD_TEXT_CHANGE:
		{
			jstring text_java = event->keyboard.text_str ? jnistr_from_ascii(env, event->keyboard.text_str) : NULL;
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_keyboard_text_change_meth,
							  text_java);
			if(text_java)
				E->DeleteLocalRef(env, text_java);
			break;
		}
		case CHIAKI_EVENT_KEYBOARD_REMOTE_CLOSE:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_keyboard_remote_close_meth);
			break;
		case CHIAKI_EVENT_TRIGGER_EFFECTS:
		{
			jbyteArray left_arr = jnibytearray_create(env, event->trigger_effects.left, sizeof(event->trigger_effects.left));
			jbyteArray right_arr = jnibytearray_create(env, event->trigger_effects.right, sizeof(event->trigger_effects.right));
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_trigger_effects_meth,
							  (jint)event->trigger_effects.type_left,
							  (jint)event->trigger_effects.type_right,
							  left_arr, right_arr);
			E->DeleteLocalRef(env, left_arr);
			E->DeleteLocalRef(env, right_arr);
			break;
		}
		case CHIAKI_EVENT_MOTION_RESET:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_motion_reset_meth);
			break;
		case CHIAKI_EVENT_LED_COLOR:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_led_color_meth,
							  (jint)event->led_state[0],
							  (jint)event->led_state[1],
							  (jint)event->led_state[2]);
			break;
		case CHIAKI_EVENT_PLAYER_INDEX:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_player_index_meth,
							  (jint)event->player_index);
			break;
		case CHIAKI_EVENT_HAPTIC_INTENSITY:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_haptic_intensity_meth,
							  (jint)event->intensity);
			break;
		case CHIAKI_EVENT_TRIGGER_INTENSITY:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_trigger_intensity_meth,
							  (jint)event->intensity);
			break;
		case CHIAKI_EVENT_VIDEO_FEC_FAILURE:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_video_fec_failure_meth,
							  (jint)event->video_fec_failure.frame_index,
							  (jboolean)event->video_fec_failure.idr_request_sent);
			break;
		case CHIAKI_EVENT_NICKNAME_RECEIVED:
		{
			jstring nick_java = jnistr_from_ascii(env, event->server_nickname);
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_nickname_received_meth,
							  nick_java);
			if(nick_java)
				E->DeleteLocalRef(env, nick_java);
			break;
		}
		case CHIAKI_EVENT_HOLEPUNCH:
			E->CallVoidMethod(env, session->java_session,
							  session->java_session_event_holepunch_meth,
							  (jboolean)event->data_holepunch.finished);
			break;
		default:
			break;
	}

	E->PopLocalFrame(env, NULL);
}

static void android_chiaki_cant_display_cb(void *user, bool cant_display)
{
	AndroidChiakiSession *session = user;
	JNIEnv *env = attach_thread_jni();
	if(!env)
		return;
	E->CallVoidMethod(env, session->java_session, session->java_session_event_cant_display_meth, (jboolean)cant_display);
}

static void android_chiaki_haptics_header_cb(ChiakiAudioHeader *header, void *user)
{
	AndroidChiakiSession *session = user;
	JNIEnv *env = attach_thread_jni();
	if(!env)
		return;
	E->CallVoidMethod(env, session->java_session, session->java_session_event_haptics_header_meth,
					  (jint)header->channels, (jint)header->bits, (jint)header->rate, (jint)header->frame_size);
}

static void android_chiaki_haptics_frame_cb(uint8_t *buf, size_t buf_size, void *user)
{
	AndroidChiakiSession *session = user;
	if(!session || !buf || buf_size == 0)
		return;
	JNIEnv *env = attach_thread_jni();
	if(!env)
		return;
	if(E->PushLocalFrame(env, 8) < 0)
		return;
	jbyteArray arr = jnibytearray_create(env, buf, buf_size);
	if(arr)
		E->CallVoidMethod(env, session->java_session, session->java_session_event_haptics_frame_meth, arr);
	E->PopLocalFrame(env, NULL);
}

JNIEXPORT void JNICALL JNI_FCN(sessionCreate)(JNIEnv *env, jobject obj, jobject result, jobject connect_info_obj, jstring log_file_str, jboolean log_verbose, jobject java_session)
{
	AndroidChiakiSession *session = NULL;
	ChiakiLog *log = malloc(sizeof(ChiakiLog));
	const char *log_file = log_file_str ? E->GetStringUTFChars(env, log_file_str, NULL) : NULL;
	android_chiaki_file_log_init(log, log_verbose ? CHIAKI_LOG_ALL : (CHIAKI_LOG_ALL & ~CHIAKI_LOG_VERBOSE), log_file);
	if(log_file)
		E->ReleaseStringUTFChars(env, log_file_str, log_file);

	ChiakiErrorCode err = CHIAKI_ERR_SUCCESS;
	char *host_str = NULL;

	jclass result_class = E->GetObjectClass(env, result);

	jclass connect_info_class = E->GetObjectClass(env, connect_info_obj);
	jboolean ps5 = E->GetBooleanField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "ps5", "Z"));
	jstring host_string = E->GetObjectField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "host", "Ljava/lang/String;"));
	jbyteArray regist_key_array = E->GetObjectField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "registKey", "[B"));
	jbyteArray morning_array = E->GetObjectField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "morning", "[B"));
	jobject connect_video_profile_obj = E->GetObjectField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "videoProfile", "L"BASE_PACKAGE"/ConnectVideoProfile;"));
	jclass connect_video_profile_class = E->GetObjectClass(env, connect_video_profile_obj);

	ChiakiConnectInfo connect_info = { 0 };
	connect_info.ps5 = ps5;

	const char *str_borrow = E->GetStringUTFChars(env, host_string, NULL);
	connect_info.host = host_str = strdup(str_borrow);
	E->ReleaseStringUTFChars(env, host_string, str_borrow);
	if(!connect_info.host)
	{
		err = CHIAKI_ERR_MEMORY;
		goto beach;
	}

	if(E->GetArrayLength(env, regist_key_array) != sizeof(connect_info.regist_key))
	{
		CHIAKI_LOGE(log, "Regist Key passed from Java has invalid length");
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}
	jbyte *bytes = E->GetByteArrayElements(env, regist_key_array, NULL);
	memcpy(connect_info.regist_key, bytes, sizeof(connect_info.regist_key));
	E->ReleaseByteArrayElements(env, regist_key_array, bytes, JNI_ABORT);

	if(E->GetArrayLength(env, morning_array) != sizeof(connect_info.morning))
	{
		CHIAKI_LOGE(log, "Morning passed from Java has invalid length");
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}
	bytes = E->GetByteArrayElements(env, morning_array, NULL);
	memcpy(connect_info.morning, bytes, sizeof(connect_info.morning));
	E->ReleaseByteArrayElements(env, morning_array, bytes, JNI_ABORT);

	connect_info.video_profile.width = (unsigned int)E->GetIntField(env, connect_video_profile_obj, E->GetFieldID(env, connect_video_profile_class, "width", "I"));
	connect_info.video_profile.height = (unsigned int)E->GetIntField(env, connect_video_profile_obj, E->GetFieldID(env, connect_video_profile_class, "height", "I"));
	connect_info.video_profile.max_fps = (unsigned int)E->GetIntField(env, connect_video_profile_obj, E->GetFieldID(env, connect_video_profile_class, "maxFPS", "I"));
	connect_info.video_profile.bitrate = (unsigned int)E->GetIntField(env, connect_video_profile_obj, E->GetFieldID(env, connect_video_profile_class, "bitrate", "I"));

	jobject codec_obj = E->GetObjectField(env, connect_video_profile_obj, E->GetFieldID(env, connect_video_profile_class, "codec", "L"BASE_PACKAGE"/Codec;"));
	jclass codec_class = E->GetObjectClass(env, codec_obj);
	jint target_value = E->GetIntField(env, codec_obj, E->GetFieldID(env, codec_class, "value", "I"));
	connect_info.video_profile.codec = (ChiakiCodec)target_value;

	connect_info.video_profile_auto_downgrade = (bool)E->GetBooleanField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "videoProfileAutoDowngrade", "Z"));
	connect_info.enable_keyboard = (bool)E->GetBooleanField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "enableKeyboard", "Z"));
	connect_info.enable_dualsense = (bool)E->GetBooleanField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "enableDualsense", "Z"));
	connect_info.auto_regist = (bool)E->GetBooleanField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "autoRegist", "Z"));
	jlong holepunch_ptr = E->GetLongField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "holepunchSessionPtr", "J"));
	if(holepunch_ptr != 0)
		connect_info.holepunch_session = (ChiakiHolepunchSession)holepunch_ptr;
	jbyteArray psn_account_id_array = E->GetObjectField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "psnAccountId", "[B"));
	if(psn_account_id_array && E->GetArrayLength(env, psn_account_id_array) == sizeof(connect_info.psn_account_id))
		E->GetByteArrayRegion(env, psn_account_id_array, 0, sizeof(connect_info.psn_account_id), (jbyte *)connect_info.psn_account_id);
	connect_info.packet_loss_max = (double)E->GetDoubleField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "packetLossMax", "D"));
	connect_info.enable_idr_on_fec_failure = (bool)E->GetBooleanField(env, connect_info_obj, E->GetFieldID(env, connect_info_class, "enableIdrOnFecFailure", "Z"));

	session = CHIAKI_NEW(AndroidChiakiSession);
	if(!session)
	{
		err = CHIAKI_ERR_MEMORY;
		goto beach;
	}
	memset(session, 0, sizeof(AndroidChiakiSession));
	session->log = log;
	err = android_chiaki_video_decoder_init(&session->video_decoder, log, connect_info.video_profile.width, connect_info.video_profile.height,
			connect_info.ps5 ? connect_info.video_profile.codec : CHIAKI_CODEC_H264);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		free(session);
		session = NULL;
		goto beach;
	}

	err = android_chiaki_audio_decoder_init(&session->audio_decoder, log);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		android_chiaki_video_decoder_fini(&session->video_decoder);
		free(session);
		session = NULL;
		goto beach;
	}

	session->audio_output = android_chiaki_audio_output_new(log);

	ChiakiAudioSink audio_sink;
#if CHIAKI_LIB_ENABLE_OPUS
	session->use_libopus = (chiaki_runtime_tuning_get_audio_backend() == CHIAKI_AUDIO_BACKEND_LIBOPUS);
	if(session->use_libopus)
	{
		session->opus_channels = 2;
		chiaki_opus_decoder_init(&session->opus_decoder, log);
		chiaki_opus_decoder_set_cb(&session->opus_decoder, opus_settings_adapter_cb, opus_frame_adapter_cb, session);
		chiaki_opus_decoder_get_sink(&session->opus_decoder, &audio_sink);
	}
	else
	{
		android_chiaki_audio_decoder_set_cb(&session->audio_decoder, android_chiaki_audio_output_settings, android_chiaki_audio_output_frame, session->audio_output);
		android_chiaki_audio_decoder_get_sink(&session->audio_decoder, &audio_sink);
	}
#else
	session->use_libopus = false;
	android_chiaki_audio_decoder_set_cb(&session->audio_decoder, android_chiaki_audio_output_settings, android_chiaki_audio_output_frame, session->audio_output);
	android_chiaki_audio_decoder_get_sink(&session->audio_decoder, &audio_sink);
#endif

	err = chiaki_session_init(&session->session, &connect_info, log);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(log, "JNI ChiakiSession failed to init");
		android_chiaki_video_decoder_fini(&session->video_decoder);
#if CHIAKI_LIB_ENABLE_OPUS
		if(session->use_libopus)
			chiaki_opus_decoder_fini(&session->opus_decoder);
#endif
		android_chiaki_audio_decoder_fini(&session->audio_decoder);
		android_chiaki_audio_output_free(session->audio_output);
		free(session);
		session = NULL;
		goto beach;
	}

	session->java_session = E->NewGlobalRef(env, java_session);
	session->java_session_class = E->NewGlobalRef(env, E->GetObjectClass(env, session->java_session));
	session->java_session_event_connected_meth = E->GetMethodID(env, session->java_session_class, "eventConnected", "()V");
	session->java_session_event_login_pin_request_meth = E->GetMethodID(env, session->java_session_class, "eventLoginPinRequest", "(Z)V");
	session->java_session_event_quit_meth = E->GetMethodID(env, session->java_session_class, "eventQuit", "(ILjava/lang/String;)V");
	session->java_session_event_rumble_meth = E->GetMethodID(env, session->java_session_class, "eventRumble", "(II)V");
	session->java_session_event_keyboard_open_meth = E->GetMethodID(env, session->java_session_class, "eventKeyboardOpen", "()V");
	session->java_session_event_keyboard_text_change_meth = E->GetMethodID(env, session->java_session_class, "eventKeyboardTextChange", "(Ljava/lang/String;)V");
	session->java_session_event_keyboard_remote_close_meth = E->GetMethodID(env, session->java_session_class, "eventKeyboardRemoteClose", "()V");
	session->java_session_event_trigger_effects_meth = E->GetMethodID(env, session->java_session_class, "eventTriggerEffects", "(II[B[B)V");
	session->java_session_event_motion_reset_meth = E->GetMethodID(env, session->java_session_class, "eventMotionReset", "()V");
	session->java_session_event_led_color_meth = E->GetMethodID(env, session->java_session_class, "eventLedColor", "(III)V");
	session->java_session_event_player_index_meth = E->GetMethodID(env, session->java_session_class, "eventPlayerIndex", "(I)V");
	session->java_session_event_haptic_intensity_meth = E->GetMethodID(env, session->java_session_class, "eventHapticIntensity", "(I)V");
	session->java_session_event_trigger_intensity_meth = E->GetMethodID(env, session->java_session_class, "eventTriggerIntensity", "(I)V");
	session->java_session_event_video_fec_failure_meth = E->GetMethodID(env, session->java_session_class, "eventVideoFecFailure", "(IZ)V");
	session->java_session_event_nickname_received_meth = E->GetMethodID(env, session->java_session_class, "eventNicknameReceived", "(Ljava/lang/String;)V");
	session->java_session_event_holepunch_meth = E->GetMethodID(env, session->java_session_class, "eventHolepunch", "(Z)V");
	session->java_session_event_cant_display_meth = E->GetMethodID(env, session->java_session_class, "eventCantDisplay", "(Z)V");
	session->java_session_event_haptics_header_meth = E->GetMethodID(env, session->java_session_class, "eventHapticsHeader", "(IIII)V");
	session->java_session_event_haptics_frame_meth = E->GetMethodID(env, session->java_session_class, "eventHapticsFrame", "([B)V");

	jclass controller_state_class = E->FindClass(env, BASE_PACKAGE"/ControllerState");
	session->java_controller_state_buttons = E->GetFieldID(env, controller_state_class, "buttons", "I");
	session->java_controller_state_l2_state = E->GetFieldID(env, controller_state_class, "l2State", "B");
	session->java_controller_state_r2_state = E->GetFieldID(env, controller_state_class, "r2State", "B");
	session->java_controller_state_left_x = E->GetFieldID(env, controller_state_class, "leftX", "S");
	session->java_controller_state_left_y = E->GetFieldID(env, controller_state_class, "leftY", "S");
	session->java_controller_state_right_x = E->GetFieldID(env, controller_state_class, "rightX", "S");
	session->java_controller_state_right_y = E->GetFieldID(env, controller_state_class, "rightY", "S");
	session->java_controller_state_touches = E->GetFieldID(env, controller_state_class, "touches", "[L"BASE_PACKAGE"/ControllerTouch;");
	session->java_controller_state_gyro_x = E->GetFieldID(env, controller_state_class, "gyroX", "F");
	session->java_controller_state_gyro_y = E->GetFieldID(env, controller_state_class, "gyroY", "F");
	session->java_controller_state_gyro_z = E->GetFieldID(env, controller_state_class, "gyroZ", "F");
	session->java_controller_state_accel_x = E->GetFieldID(env, controller_state_class, "accelX", "F");
	session->java_controller_state_accel_y = E->GetFieldID(env, controller_state_class, "accelY", "F");
	session->java_controller_state_accel_z = E->GetFieldID(env, controller_state_class, "accelZ", "F");
	session->java_controller_state_orient_x = E->GetFieldID(env, controller_state_class, "orientX", "F");
	session->java_controller_state_orient_y = E->GetFieldID(env, controller_state_class, "orientY", "F");
	session->java_controller_state_orient_z = E->GetFieldID(env, controller_state_class, "orientZ", "F");
	session->java_controller_state_orient_w = E->GetFieldID(env, controller_state_class, "orientW", "F");

	jclass controller_touch_class = E->FindClass(env, BASE_PACKAGE"/ControllerTouch");
	session->java_controller_touch_x = E->GetFieldID(env, controller_touch_class, "x", "S");
	session->java_controller_touch_y = E->GetFieldID(env, controller_touch_class, "y", "S");
	session->java_controller_touch_id = E->GetFieldID(env, controller_touch_class, "id", "B");

	chiaki_session_set_event_cb(&session->session, android_chiaki_event_cb, session);
	chiaki_session_set_video_sample_cb(&session->session, android_chiaki_video_decoder_video_sample, &session->video_decoder);

	chiaki_session_set_audio_sink(&session->session, &audio_sink);

	if(connect_info.enable_dualsense)
	{
		ChiakiAudioSink haptics_sink = { 0 };
		haptics_sink.user = session;
		haptics_sink.header_cb = android_chiaki_haptics_header_cb;
		haptics_sink.frame_cb = android_chiaki_haptics_frame_cb;
		chiaki_session_set_haptics_sink(&session->session, &haptics_sink);
	}

beach:
	if(!session && log)
	{
		android_chiaki_file_log_fini(log);
		free(log);
	}

	free(host_str);
	E->SetIntField(env, result, E->GetFieldID(env, result_class, "errorCode", "I"), (jint)err);
	E->SetLongField(env, result, E->GetFieldID(env, result_class, "ptr", "J"), (jlong)session);
}

JNIEXPORT void JNICALL JNI_FCN(sessionFree)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session)
		return;
	CHIAKI_LOGI(session->log, "Shutting down JNI Session");
	chiaki_session_fini(&session->session);
	android_chiaki_video_decoder_fini(&session->video_decoder);
#if CHIAKI_LIB_ENABLE_OPUS
	if(session->use_libopus)
		chiaki_opus_decoder_fini(&session->opus_decoder);
#endif
	android_chiaki_audio_decoder_fini(&session->audio_decoder);
	android_chiaki_audio_output_free(session->audio_output);
	android_chiaki_adpf_fini();
	E->DeleteGlobalRef(env, session->java_session);
	E->DeleteGlobalRef(env, session->java_session_class);
	CHIAKI_LOGI(session->log, "JNI Session has quit");
	android_chiaki_file_log_fini(session->log);
	free(session->log);
	free(session);
}

JNIEXPORT jint JNICALL JNI_FCN(sessionStart)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	CHIAKI_LOGI(session->log, "Start JNI Session");
	return chiaki_session_start(&session->session);
}

JNIEXPORT jint JNICALL JNI_FCN(sessionStop)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	CHIAKI_LOGI(session->log, "Stop JNI Session");
	return chiaki_session_stop(&session->session);
}

JNIEXPORT jint JNICALL JNI_FCN(sessionJoin)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	CHIAKI_LOGI(session->log, "Join JNI Session");
	return chiaki_session_join(&session->session);
}

JNIEXPORT void JNICALL JNI_FCN(sessionSetSurface)(JNIEnv *env, jobject obj, jlong ptr, jobject surface)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	android_chiaki_video_decoder_set_surface(&session->video_decoder, env, surface);
}

JNIEXPORT void JNICALL JNI_FCN(sessionSetControllerState)(JNIEnv *env, jobject obj, jlong ptr, jobject controller_state_java)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	ChiakiControllerState controller_state;
	chiaki_controller_state_set_idle(&controller_state);
	controller_state.buttons = (uint32_t)E->GetIntField(env, controller_state_java, session->java_controller_state_buttons);
	controller_state.l2_state = (uint8_t)E->GetByteField(env, controller_state_java, session->java_controller_state_l2_state);
	controller_state.r2_state = (uint8_t)E->GetByteField(env, controller_state_java, session->java_controller_state_r2_state);
	controller_state.left_x = (int16_t)E->GetShortField(env, controller_state_java, session->java_controller_state_left_x);
	controller_state.left_y = (int16_t)E->GetShortField(env, controller_state_java, session->java_controller_state_left_y);
	controller_state.right_x = (int16_t)E->GetShortField(env, controller_state_java, session->java_controller_state_right_x);
	controller_state.right_y = (int16_t)E->GetShortField(env, controller_state_java, session->java_controller_state_right_y);
	jobjectArray touch_array = E->GetObjectField(env, controller_state_java, session->java_controller_state_touches);
	size_t touch_array_len = (size_t)E->GetArrayLength(env, touch_array);
	for(size_t i = 0; i < CHIAKI_CONTROLLER_TOUCHES_MAX; i++)
	{
		if(i < touch_array_len)
		{
			jobject touch = E->GetObjectArrayElement(env, touch_array, i);
			controller_state.touches[i].x = (uint16_t)E->GetShortField(env, touch, session->java_controller_touch_x);
			controller_state.touches[i].y = (uint16_t)E->GetShortField(env, touch, session->java_controller_touch_y);
			controller_state.touches[i].id = (int8_t)E->GetByteField(env, touch, session->java_controller_touch_id);
			E->DeleteLocalRef(env, touch);
		}
		else
		{
			controller_state.touches[i].x = 0;
			controller_state.touches[i].y = 0;
			controller_state.touches[i].id = -1;
		}
	}
	controller_state.gyro_x = E->GetFloatField(env, controller_state_java, session->java_controller_state_gyro_x);
	controller_state.gyro_y = E->GetFloatField(env, controller_state_java, session->java_controller_state_gyro_y);
	controller_state.gyro_z = E->GetFloatField(env, controller_state_java, session->java_controller_state_gyro_z);
	controller_state.accel_x = E->GetFloatField(env, controller_state_java, session->java_controller_state_accel_x);
	controller_state.accel_y = E->GetFloatField(env, controller_state_java, session->java_controller_state_accel_y);
	controller_state.accel_z = E->GetFloatField(env, controller_state_java, session->java_controller_state_accel_z);
	controller_state.orient_x = E->GetFloatField(env, controller_state_java, session->java_controller_state_orient_x);
	controller_state.orient_y = E->GetFloatField(env, controller_state_java, session->java_controller_state_orient_y);
	controller_state.orient_z = E->GetFloatField(env, controller_state_java, session->java_controller_state_orient_z);
	controller_state.orient_w = E->GetFloatField(env, controller_state_java, session->java_controller_state_orient_w);
	chiaki_session_set_controller_state(&session->session, &controller_state);
}

JNIEXPORT void JNICALL JNI_FCN(sessionSetControllerStateFast)(JNIEnv *env, jobject obj, jlong ptr,
		jint buttons, jbyte l2_state, jbyte r2_state, jshort left_x, jshort left_y, jshort right_x, jshort right_y,
		jint t0_x, jint t0_y, jbyte t0_id, jint t1_x, jint t1_y, jbyte t1_id,
		jfloat gyro_x, jfloat gyro_y, jfloat gyro_z,
		jfloat accel_x, jfloat accel_y, jfloat accel_z,
		jfloat orient_x, jfloat orient_y, jfloat orient_z, jfloat orient_w)
{
	(void)env; (void)obj;
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session) return;
	ChiakiControllerState controller_state;
	chiaki_controller_state_set_idle(&controller_state);
	controller_state.buttons = (uint32_t)buttons;
	controller_state.l2_state = (uint8_t)l2_state;
	controller_state.r2_state = (uint8_t)r2_state;
	controller_state.left_x = (int16_t)left_x;
	controller_state.left_y = (int16_t)left_y;
	controller_state.right_x = (int16_t)right_x;
	controller_state.right_y = (int16_t)right_y;
	controller_state.touches[0].x = (uint16_t)t0_x;
	controller_state.touches[0].y = (uint16_t)t0_y;
	controller_state.touches[0].id = (int8_t)t0_id;
	controller_state.touches[1].x = (uint16_t)t1_x;
	controller_state.touches[1].y = (uint16_t)t1_y;
	controller_state.touches[1].id = (int8_t)t1_id;
	controller_state.gyro_x = gyro_x;
	controller_state.gyro_y = gyro_y;
	controller_state.gyro_z = gyro_z;
	controller_state.accel_x = accel_x;
	controller_state.accel_y = accel_y;
	controller_state.accel_z = accel_z;
	controller_state.orient_x = orient_x;
	controller_state.orient_y = orient_y;
	controller_state.orient_z = orient_z;
	controller_state.orient_w = orient_w;
	chiaki_session_set_controller_state(&session->session, &controller_state);
}

JNIEXPORT void JNICALL JNI_FCN(sessionSetLoginPin)(JNIEnv *env, jobject obj, jlong ptr, jstring pin_java)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	const char *pin = E->GetStringUTFChars(env, pin_java, NULL);
	chiaki_session_set_login_pin(&session->session, (const uint8_t *)pin, strlen(pin));
	E->ReleaseStringUTFChars(env, pin_java, pin);
}

typedef struct android_discovery_service_t
{
	ChiakiDiscoveryService service;
	jobject java_service;
	jclass java_service_class;
	jmethodID java_service_hosts_updated_meth;

	jclass host_class;
	jmethodID host_ctor;
	jobject host_state_unknown;
	jobject host_state_ready;
	jobject host_state_standby;
} AndroidDiscoveryService;

static void android_discovery_service_cb(ChiakiDiscoveryHost *hosts, size_t hosts_count, void *user)
{
	AndroidDiscoveryService *service = user;

	CHIAKI_LOGI(&global_log, "JNI Discovery Callback got %llu hosts", (unsigned long long)hosts_count);

	JNIEnv *env = attach_thread_jni();
	if(!env)
		return;

	if(E->PushLocalFrame(env, 64) < 0)
		return;

	jobjectArray r = E->NewObjectArray(env, hosts_count, service->host_class, NULL);

	for(size_t i=0; i<hosts_count; i++)
	{
		jobject state;
		ChiakiDiscoveryHost *host = hosts + i;
		switch(host->state)
		{
			case CHIAKI_DISCOVERY_HOST_STATE_STANDBY:
				state = service->host_state_standby;
				break;
			case CHIAKI_DISCOVERY_HOST_STATE_READY:
				state = service->host_state_ready;
				break;
			default:
				state = service->host_state_unknown;
				break;
		}

		jobject s_addr = jnistr_from_utf8(env, host->host_addr);
		jobject s_sys = jnistr_from_utf8(env, host->system_version);
		jobject s_proto = jnistr_from_utf8(env, host->device_discovery_protocol_version);
		jobject s_name = jnistr_from_utf8(env, host->host_name);
		jobject s_type = jnistr_from_utf8(env, host->host_type);
		jobject s_id = jnistr_from_utf8(env, host->host_id);
		jobject s_title = jnistr_from_utf8(env, host->running_app_titleid);
		jobject s_app = jnistr_from_utf8(env, host->running_app_name);

		jobject o = E->NewObject(env, service->host_class, service->host_ctor,
				state,
				host->host_request_port,
				s_addr,
				s_sys,
				s_proto,
				s_name,
				s_type,
				s_id,
				s_title,
				s_app);

		E->SetObjectArrayElement(env, r, i, o);
		E->DeleteLocalRef(env, o);
		if(s_addr) E->DeleteLocalRef(env, s_addr);
		if(s_sys) E->DeleteLocalRef(env, s_sys);
		if(s_proto) E->DeleteLocalRef(env, s_proto);
		if(s_name) E->DeleteLocalRef(env, s_name);
		if(s_type) E->DeleteLocalRef(env, s_type);
		if(s_id) E->DeleteLocalRef(env, s_id);
		if(s_title) E->DeleteLocalRef(env, s_title);
		if(s_app) E->DeleteLocalRef(env, s_app);
	}

	E->CallVoidMethod(env, service->java_service, service->java_service_hosts_updated_meth, r);

	E->PopLocalFrame(env, NULL);
}

static ChiakiErrorCode sockaddr_from_java(JNIEnv *env, jobject /*InetSocketAddress*/ sockaddr_obj, struct sockaddr **addr, size_t *addr_size)
{
	jclass sockaddr_class = E->GetObjectClass(env, sockaddr_obj);
	uint16_t port = (uint16_t)E->CallIntMethod(env, sockaddr_obj, E->GetMethodID(env, sockaddr_class, "getPort", "()I"));
	jobject addr_obj = E->CallObjectMethod(env, sockaddr_obj, E->GetMethodID(env, sockaddr_class, "getAddress", "()Ljava/net/InetAddress;"));
	jclass addr_class = E->GetObjectClass(env, addr_obj);
	jbyteArray addr_byte_array = E->CallObjectMethod(env, addr_obj, E->GetMethodID(env, addr_class, "getAddress", "()[B"));
	jsize addr_byte_array_len = E->GetArrayLength(env, addr_byte_array);

	if(addr_byte_array_len == 4)
	{
		struct sockaddr_in *inaddr = CHIAKI_NEW(struct sockaddr_in);
		if(!inaddr)
			return CHIAKI_ERR_MEMORY;
		memset(inaddr, 0, sizeof(*inaddr));
		inaddr->sin_family = AF_INET;
		jbyte *bytes = E->GetByteArrayElements(env, addr_byte_array, NULL);
		memcpy(&inaddr->sin_addr.s_addr, bytes, sizeof(inaddr->sin_addr.s_addr));
		E->ReleaseByteArrayElements(env, addr_byte_array, bytes, JNI_ABORT);
		inaddr->sin_port = htons(port);

		*addr = (struct sockaddr *)inaddr;
		*addr_size = sizeof(*inaddr);
	}
	else if(addr_byte_array_len == 0x10)
	{
		struct sockaddr_in6 *inaddr6 = CHIAKI_NEW(struct sockaddr_in6);
		if(!inaddr6)
			return CHIAKI_ERR_MEMORY;
		memset(inaddr6, 0, sizeof(*inaddr6));
		inaddr6->sin6_family = AF_INET6;
		jbyte *bytes = E->GetByteArrayElements(env, addr_byte_array, NULL);
		memcpy(&inaddr6->sin6_addr.in6_u, bytes, sizeof(inaddr6->sin6_addr.in6_u));
		E->ReleaseByteArrayElements(env, addr_byte_array, bytes, JNI_ABORT);
		inaddr6->sin6_port = htons(port);

		*addr = (struct sockaddr *)inaddr6;
		*addr_size = sizeof(*inaddr6);
	}
	else
		return CHIAKI_ERR_INVALID_DATA;

	return CHIAKI_ERR_SUCCESS;
}

JNIEXPORT void JNICALL JNI_FCN(discoveryServiceCreate)(JNIEnv *env, jobject obj, jobject result, jobject options_obj, jobject java_service)
{
	jclass result_class = E->GetObjectClass(env, result);
	ChiakiErrorCode err = CHIAKI_ERR_SUCCESS;
	ChiakiDiscoveryServiceOptions options = { 0 };

	AndroidDiscoveryService *service = CHIAKI_NEW(AndroidDiscoveryService);
	if(!service)
	{
		err = CHIAKI_ERR_MEMORY;
		goto beach;
	}

	jclass options_class = E->GetObjectClass(env, options_obj);

	options.hosts_max = (size_t)E->GetLongField(env, options_obj, E->GetFieldID(env, options_class, "hostsMax", "J"));
	options.host_drop_pings = (uint64_t)E->GetLongField(env, options_obj, E->GetFieldID(env, options_class, "hostDropPings", "J"));
	options.ping_ms = (uint64_t)E->GetLongField(env, options_obj, E->GetFieldID(env, options_class, "pingMs", "J"));
	options.cb = android_discovery_service_cb;
	options.cb_user = service;

	struct sockaddr *send_addr_tmp = NULL;
	err = sockaddr_from_java(env, E->GetObjectField(env, options_obj, E->GetFieldID(env, options_class, "sendAddr", "Ljava/net/InetSocketAddress;")), &send_addr_tmp, &options.send_addr_size);
	options.send_addr = (struct sockaddr_storage *)send_addr_tmp;
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(&global_log, "Failed to get sockaddr from InetSocketAddress");
		goto beach;
	}

	service->java_service = E->NewGlobalRef(env, java_service);
	service->java_service_class = E->GetObjectClass(env, service->java_service);
	service->java_service_hosts_updated_meth = E->GetMethodID(env, service->java_service_class, "hostsUpdated", "([L"BASE_PACKAGE"/DiscoveryHost;)V");

	service->host_class = E->NewGlobalRef(env, E->FindClass(env, BASE_PACKAGE"/DiscoveryHost"));
	service->host_ctor = E->GetMethodID(env, service->host_class, "<init>", "("
		"L"BASE_PACKAGE"/DiscoveryHost$State;"
		"S" // hostRequestPort: UShort
		"Ljava/lang/String;" // hostAddr: String?,
		"Ljava/lang/String;" // systemVersion: String?,
		"Ljava/lang/String;" // deviceDiscoveryProtocolVersion: String?,
		"Ljava/lang/String;" // hostName: String?,
		"Ljava/lang/String;" // hostType: String?,
		"Ljava/lang/String;" // hostId: String?,
		"Ljava/lang/String;" // runningAppTitleid: String?,
		"Ljava/lang/String;" // runningAppName: String?
		")V");

	jclass host_state_class = E->FindClass(env, BASE_PACKAGE"/DiscoveryHost$State");
	service->host_state_unknown = E->NewGlobalRef(env, E->GetStaticObjectField(env, host_state_class, E->GetStaticFieldID(env, host_state_class, "UNKNOWN", "L"BASE_PACKAGE"/DiscoveryHost$State;")));
	service->host_state_standby = E->NewGlobalRef(env, E->GetStaticObjectField(env, host_state_class, E->GetStaticFieldID(env, host_state_class, "STANDBY", "L"BASE_PACKAGE"/DiscoveryHost$State;")));
	service->host_state_ready = E->NewGlobalRef(env, E->GetStaticObjectField(env, host_state_class, E->GetStaticFieldID(env, host_state_class, "READY", "L"BASE_PACKAGE"/DiscoveryHost$State;")));


	err = chiaki_discovery_service_init(&service->service, &options, &global_log);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(&global_log, "Failed to create discovery service (JNI)");
		E->DeleteGlobalRef(env, service->java_service);
		E->DeleteGlobalRef(env, service->host_state_unknown);
		E->DeleteGlobalRef(env, service->host_state_standby);
		E->DeleteGlobalRef(env, service->host_state_ready);
		E->DeleteGlobalRef(env, service->host_class);
		free(service);
		goto beach;
	}

beach:
	free(options.send_addr);
	E->SetIntField(env, result, E->GetFieldID(env, result_class, "errorCode", "I"), (jint)err);
	E->SetLongField(env, result, E->GetFieldID(env, result_class, "ptr", "J"), (jlong)service);
}

JNIEXPORT void JNICALL JNI_FCN(discoveryServiceFree)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidDiscoveryService *service = (AndroidDiscoveryService *)ptr;
	if(!service)
		return;
	chiaki_discovery_service_fini(&service->service);
	E->DeleteGlobalRef(env, service->java_service);
	E->DeleteGlobalRef(env, service->host_state_unknown);
	E->DeleteGlobalRef(env, service->host_state_standby);
	E->DeleteGlobalRef(env, service->host_state_ready);
	E->DeleteGlobalRef(env, service->host_class);
	free(service);
}

JNIEXPORT jint JNICALL JNI_FCN(discoveryServiceWakeup)(JNIEnv *env, jobject obj, jlong ptr, jstring host_string, jlong user_credential, jboolean ps5)
{
	AndroidDiscoveryService *service = (AndroidDiscoveryService *)ptr;
	const char *host = E->GetStringUTFChars(env, host_string, NULL);
	ChiakiErrorCode r = chiaki_discovery_wakeup(&global_log, service ? &service->service.discovery : NULL, host, (uint64_t)user_credential, ps5);
	E->ReleaseStringUTFChars(env, host_string, host);
	return r;
}


typedef struct android_chiaki_regist_t
{
	AndroidChiakiJNILog log;
	ChiakiRegist regist;

	jobject java_regist;
	jmethodID java_regist_event_meth;

	jclass java_target_class;

	jobject java_regist_event_canceled;
	jobject java_regist_event_failed;
	jclass java_regist_event_success_class;
	jmethodID java_regist_event_success_ctor;

	jclass java_regist_host_class;
	jmethodID java_regist_host_ctor;
} AndroidChiakiRegist;

static jobject create_jni_target(JNIEnv *env, jclass target_class, ChiakiTarget target)
{
	jmethodID meth = E->GetStaticMethodID(env, target_class, "fromValue", "(I)L"BASE_PACKAGE"/Target;");
	return E->CallStaticObjectMethod(env, target_class, meth, (jint)target);
}

static void android_chiaki_regist_cb(ChiakiRegistEvent *event, void *user)
{
	AndroidChiakiRegist *regist = user;

	JNIEnv *env = attach_thread_jni();
	if(!env)
		return;

	jobject java_event = NULL;
	switch(event->type)
	{
		case CHIAKI_REGIST_EVENT_TYPE_FINISHED_CANCELED:
			java_event = regist->java_regist_event_canceled;
			break;
		case CHIAKI_REGIST_EVENT_TYPE_FINISHED_FAILED:
			java_event = regist->java_regist_event_failed;
			break;
		case CHIAKI_REGIST_EVENT_TYPE_FINISHED_SUCCESS:
		{
			ChiakiRegisteredHost *host = event->registered_host;
			jobject java_host = E->NewObject(env, regist->java_regist_host_class, regist->java_regist_host_ctor,
					create_jni_target(env, regist->java_target_class, host->target),
					jnistr_from_ascii(env, host->ap_ssid),
					jnistr_from_ascii(env, host->ap_bssid),
					jnistr_from_ascii(env, host->ap_key),
					jnistr_from_ascii(env, host->ap_name),
					jnibytearray_create(env, host->server_mac, sizeof(host->server_mac)),
					jnistr_from_ascii(env, host->server_nickname),
					jnibytearray_create(env, (const uint8_t *)host->rp_regist_key, sizeof(host->rp_regist_key)),
					(jint)host->rp_key_type,
					jnibytearray_create(env, host->rp_key, sizeof(host->rp_key)));
			java_event = E->NewObject(env, regist->java_regist_event_success_class, regist->java_regist_event_success_ctor, java_host);
			break;
		}
	}

	if(java_event)
		E->CallVoidMethod(env, regist->java_regist, regist->java_regist_event_meth, java_event);
}

static void android_chiaki_regist_fini_partial(JNIEnv *env, AndroidChiakiRegist *regist)
{
	android_chiaki_jni_log_fini(&regist->log, env);
	E->DeleteGlobalRef(env, regist->java_regist);
	E->DeleteGlobalRef(env, regist->java_target_class);
	E->DeleteGlobalRef(env, regist->java_regist_event_canceled);
	E->DeleteGlobalRef(env, regist->java_regist_event_failed);
	E->DeleteGlobalRef(env, regist->java_regist_event_success_class);
	E->DeleteGlobalRef(env, regist->java_regist_host_class);
}

JNIEXPORT void JNICALL JNI_FCN(registStart)(JNIEnv *env, jobject obj, jobject result, jobject regist_info_obj, jobject log_obj, jobject java_regist)
{
	jclass result_class = E->GetObjectClass(env, result);
	ChiakiErrorCode err = CHIAKI_ERR_SUCCESS;
	AndroidChiakiRegist *regist = CHIAKI_NEW(AndroidChiakiRegist);
	if(!regist)
	{
		err = CHIAKI_ERR_MEMORY;
		goto beach;
	}

	android_chiaki_jni_log_init(&regist->log, env, log_obj);

	regist->java_regist = E->NewGlobalRef(env, java_regist);
	regist->java_regist_event_meth = E->GetMethodID(env, E->GetObjectClass(env, regist->java_regist), "event", "(L"BASE_PACKAGE"/RegistEvent;)V");

	regist->java_target_class = E->NewGlobalRef(env, E->FindClass(env, BASE_PACKAGE"/Target"));

	regist->java_regist_event_canceled = E->NewGlobalRef(env, get_kotlin_global_object(env, BASE_PACKAGE"/RegistEventCanceled"));
	regist->java_regist_event_failed = E->NewGlobalRef(env, get_kotlin_global_object(env, BASE_PACKAGE"/RegistEventFailed"));
	regist->java_regist_event_success_class = E->NewGlobalRef(env, E->FindClass(env, BASE_PACKAGE"/RegistEventSuccess"));
	regist->java_regist_event_success_ctor = E->GetMethodID(env, regist->java_regist_event_success_class, "<init>", "(L"BASE_PACKAGE"/RegistHost;)V");

	regist->java_regist_host_class = E->NewGlobalRef(env, E->FindClass(env, BASE_PACKAGE"/RegistHost"));
	regist->java_regist_host_ctor = E->GetMethodID(env, regist->java_regist_host_class, "<init>", "("
			  "L"BASE_PACKAGE"/Target;" // target: Target
			  "Ljava/lang/String;" // apSsid: String
			  "Ljava/lang/String;" // apBssid: String
			  "Ljava/lang/String;" // apKey: String
			  "Ljava/lang/String;" // apName: String
			  "[B" // serverMac: ByteArray
			  "Ljava/lang/String;" // serverNickname: String
			  "[B" // rpRegistKey: ByteArray
			  "I" // rpKeyType: UInt
			  "[B" // rpKey: ByteArray
			  ")V");

	jclass regist_info_class = E->GetObjectClass(env, regist_info_obj);

	jobject target_obj = E->GetObjectField(env, regist_info_obj, E->GetFieldID(env, regist_info_class, "target", "L"BASE_PACKAGE"/Target;"));
	jclass target_class = E->GetObjectClass(env, target_obj);
	jint target_value = E->GetIntField(env, target_obj, E->GetFieldID(env, target_class, "value", "I"));

	jstring host_string = E->GetObjectField(env, regist_info_obj, E->GetFieldID(env, regist_info_class, "host", "Ljava/lang/String;"));
	jboolean broadcast = E->GetBooleanField(env, regist_info_obj, E->GetFieldID(env, regist_info_class, "broadcast", "Z"));
	jstring psn_online_id_string = E->GetObjectField(env, regist_info_obj, E->GetFieldID(env, regist_info_class, "psnOnlineId", "Ljava/lang/String;"));
	jbyteArray psn_account_id_array = E->GetObjectField(env, regist_info_obj, E->GetFieldID(env, regist_info_class, "psnAccountId", "[B"));
	jint pin = E->GetIntField(env, regist_info_obj, E->GetFieldID(env, regist_info_class, "pin", "I"));

	ChiakiRegistInfo regist_info = { 0 };
	regist_info.target = (ChiakiTarget)target_value;
	regist_info.host = E->GetStringUTFChars(env, host_string, NULL);
	regist_info.broadcast = broadcast;
	if(psn_online_id_string)
		regist_info.psn_online_id = E->GetStringUTFChars(env, psn_online_id_string, NULL);
	if(psn_account_id_array && E->GetArrayLength(env, psn_account_id_array) == sizeof(regist_info.psn_account_id))
		E->GetByteArrayRegion(env, psn_account_id_array, 0, sizeof(regist_info.psn_account_id), (jbyte *)regist_info.psn_account_id);
	regist_info.pin = (uint32_t)pin;

	err = chiaki_regist_start(&regist->regist, &regist->log.log, &regist_info, android_chiaki_regist_cb, regist);

	E->ReleaseStringUTFChars(env, host_string, regist_info.host);
	if(regist_info.psn_online_id)
		E->ReleaseStringUTFChars(env, psn_online_id_string, regist_info.psn_online_id);

	if(err != CHIAKI_ERR_SUCCESS)
	{
		android_chiaki_regist_fini_partial(env, regist);
		free(regist);
		regist = NULL;
	}

beach:
	E->SetIntField(env, result, E->GetFieldID(env, result_class, "errorCode", "I"), (jint)err);
	E->SetLongField(env, result, E->GetFieldID(env, result_class, "ptr", "J"), (jlong)regist);
}

JNIEXPORT void JNICALL JNI_FCN(registStop)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiRegist *regist = (AndroidChiakiRegist *)ptr;
	chiaki_regist_stop(&regist->regist);
}

JNIEXPORT void JNICALL JNI_FCN(registFree)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiRegist *regist = (AndroidChiakiRegist *)ptr;
	chiaki_regist_fini(&regist->regist);
	android_chiaki_regist_fini_partial(env, regist);
	free(regist);
}

/* ============================================================================
 * Extended Session Controls, Diagnostics & Sinks
 * ============================================================================ */

JNIEXPORT jint JNICALL JNI_FCN(sessionRequestIdr)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session) return CHIAKI_ERR_INVALID_DATA;
	return (jint)chiaki_session_request_idr(&session->session);
}

JNIEXPORT jint JNICALL JNI_FCN(sessionGotoBed)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session) return CHIAKI_ERR_INVALID_DATA;
	return (jint)chiaki_session_goto_bed(&session->session);
}

JNIEXPORT jint JNICALL JNI_FCN(sessionGoHome)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session) return CHIAKI_ERR_INVALID_DATA;
	return (jint)chiaki_session_go_home(&session->session);
}

JNIEXPORT jint JNICALL JNI_FCN(sessionToggleMicrophone)(JNIEnv *env, jobject obj, jlong ptr, jboolean muted)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session) return CHIAKI_ERR_INVALID_DATA;
	return (jint)chiaki_session_toggle_microphone(&session->session, (bool)muted);
}

JNIEXPORT jint JNICALL JNI_FCN(sessionConnectMicrophone)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session) return CHIAKI_ERR_INVALID_DATA;
	return (jint)chiaki_session_connect_microphone(&session->session);
}

JNIEXPORT jint JNICALL JNI_FCN(sessionKeyboardSetText)(JNIEnv *env, jobject obj, jlong ptr, jstring text_java)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session || !text_java) return CHIAKI_ERR_INVALID_DATA;
	const char *text = E->GetStringUTFChars(env, text_java, NULL);
	ChiakiErrorCode err = chiaki_session_keyboard_set_text(&session->session, text);
	E->ReleaseStringUTFChars(env, text_java, text);
	return (jint)err;
}

JNIEXPORT jint JNICALL JNI_FCN(sessionKeyboardAccept)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session) return CHIAKI_ERR_INVALID_DATA;
	return (jint)chiaki_session_keyboard_accept(&session->session);
}

JNIEXPORT jint JNICALL JNI_FCN(sessionKeyboardReject)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session) return CHIAKI_ERR_INVALID_DATA;
	return (jint)chiaki_session_keyboard_reject(&session->session);
}

JNIEXPORT jboolean JNICALL JNI_FCN(sessionGetStats)(JNIEnv *env, jobject obj, jlong ptr, jlongArray out_stats)
{
	(void)obj;
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session || !out_stats)
		return JNI_FALSE;
	jsize arr_len = E->GetArrayLength(env, out_stats);
	if(arr_len < 6)
		return JNI_FALSE;
	uint64_t received = 0;
	uint64_t lost = 0;
	chiaki_packet_stats_get_totals(&session->session.stream_connection.packet_stats, &received, &lost);

	ChiakiVideoStatsSnapshot vstats = { 0 };
	chiaki_stream_connection_get_video_stats(&session->session.stream_connection, &vstats);

	int32_t frames_lost_total = 0;
	if(session->session.stream_connection.video_receiver)
		frames_lost_total = chiaki_video_receiver_get_frames_lost_total(session->session.stream_connection.video_receiver);

	char codec_name[128] = { 0 };
	uint64_t decoded_frames = 0;
	double first_frame_ms = 0.0;
	double avg_dec_us = 0.0;
	bool fallback_used = false;
	uint64_t swaps = 0;
	uint64_t dropped_queue = 0;
	uint64_t dropped_output = 0;
	android_chiaki_video_decoder_get_stats(&session->video_decoder, codec_name, sizeof(codec_name),
			&decoded_frames, &first_frame_ms, &avg_dec_us, &fallback_used, &swaps,
			&dropped_queue, &dropped_output);

	double effective_fps = -1.0;
	uint64_t low_cadence_ms = 0;
	android_chiaki_video_decoder_get_cadence_stats(&session->video_decoder, &effective_fps, &low_cadence_ms);

	AndroidChiakiAudioStats astats = { 0 };
	android_chiaki_audio_output_get_stats(session->audio_output, &astats);

	ChiakiFeedbackSenderStats fb_stats = { 0 };
	if(chiaki_mutex_lock(&session->session.stream_connection.feedback_sender_mutex) == CHIAKI_ERR_SUCCESS)
	{
		if(session->session.stream_connection.feedback_sender_active)
			chiaki_feedback_sender_get_stats(&session->session.stream_connection.feedback_sender, &fb_stats);
		chiaki_mutex_unlock(&session->session.stream_connection.feedback_sender_mutex);
	}
	uint64_t now_us = chiaki_time_now_monotonic_us();
	jlong input_submit_us = -1;
	uint64_t latest_fb_sample_us = 0;
	uint64_t latest_fb_dur_us = 0;
	if(fb_stats.state.count > 0 && fb_stats.state.last_sample_us > latest_fb_sample_us)
	{
		latest_fb_sample_us = fb_stats.state.last_sample_us;
		latest_fb_dur_us = fb_stats.state.last_us;
	}
	if(fb_stats.history.count > 0 && fb_stats.history.last_sample_us > latest_fb_sample_us)
	{
		latest_fb_sample_us = fb_stats.history.last_sample_us;
		latest_fb_dur_us = fb_stats.history.last_us;
	}
	if(latest_fb_sample_us > 0 && now_us >= latest_fb_sample_us && (now_us - latest_fb_sample_us) <= 10000000ULL)
		input_submit_us = (jlong)latest_fb_dur_us;

	jlong buf[22];
	buf[0] = (jlong)session->session.mtu_in;
	buf[1] = (jlong)session->session.mtu_out;
	buf[2] = (jlong)session->session.rtt_us;
	buf[3] = (jlong)received;
	buf[4] = (jlong)lost;
	buf[5] = (jlong)session->session.target;
	buf[6] = vstats.valid ? (jlong)(vstats.completed_fps * 100.0) : -1;
	buf[7] = vstats.valid ? (jlong)vstats.completed_bitrate_bps : -1;
	buf[8] = (jlong)frames_lost_total;
	buf[9] = (jlong)decoded_frames;
	buf[10] = (jlong)astats.xrun_count;
	buf[11] = (jlong)(first_frame_ms * 100.0);
	buf[12] = (jlong)avg_dec_us;
	buf[13] = (effective_fps >= 0.0) ? (jlong)(effective_fps * 100.0) : -100;
	buf[14] = (jlong)low_cadence_ms;
	buf[15] = vstats.valid ? 1 : 0;
	buf[16] = vstats.target_bitrate_valid ? (jlong)vstats.target_bitrate_bps : -1;
	buf[17] = (jlong)(dropped_queue + dropped_output);
	buf[18] = input_submit_us;
	buf[19] = (jlong)dropped_queue;
	buf[20] = (jlong)dropped_output;
	buf[21] = (jlong)astats.reopen_count;
	jsize copy_len = arr_len >= 22 ? 22 : (arr_len >= 15 ? 15 : (arr_len >= 13 ? 13 : (arr_len >= 12 ? 12 : 6)));
	E->SetLongArrayRegion(env, out_stats, 0, copy_len, buf);
	return JNI_TRUE;
}

JNIEXPORT jstring JNICALL JNI_FCN(sessionGetDiagnosticsJson)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)obj;
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	char codec_name[128] = "none";
	uint64_t decoded_frames = 0;
	double first_frame_ms = 0.0;
	double avg_dec_us = 0.0;
	bool fallback_used = false;
	uint64_t swaps = 0;
	uint64_t dropped_queue = 0;
	uint64_t dropped_output = 0;
	double effective_fps = -1.0;
	uint64_t low_cadence_ms = 0;
	AndroidChiakiAudioStats astats = { 0 };
	ChiakiFeedbackSenderStats fb_stats = { 0 };
	ChiakiVideoStatsSnapshot vstats = { 0 };
	snprintf(astats.audio_api, sizeof(astats.audio_api), "%s", "none");
	snprintf(astats.sharing_mode, sizeof(astats.sharing_mode), "%s", "none");
	const char *audio_backend = "libopus";

	if(session)
	{
		android_chiaki_video_decoder_get_stats(&session->video_decoder, codec_name, sizeof(codec_name),
				&decoded_frames, &first_frame_ms, &avg_dec_us, &fallback_used, &swaps,
				&dropped_queue, &dropped_output);
		android_chiaki_video_decoder_get_cadence_stats(&session->video_decoder, &effective_fps, &low_cadence_ms);
		android_chiaki_audio_output_get_stats(session->audio_output, &astats);
		chiaki_stream_connection_get_video_stats(&session->session.stream_connection, &vstats);
		audio_backend = session->use_libopus ? "libopus" : "mediacodec";
		if(chiaki_mutex_lock(&session->session.stream_connection.feedback_sender_mutex) == CHIAKI_ERR_SUCCESS)
		{
			if(session->session.stream_connection.feedback_sender_active)
				chiaki_feedback_sender_get_stats(&session->session.stream_connection.feedback_sender, &fb_stats);
			chiaki_mutex_unlock(&session->session.stream_connection.feedback_sender_mutex);
		}
	}
	else
	{
		audio_backend = (chiaki_runtime_tuning_get_audio_backend() == CHIAKI_AUDIO_BACKEND_LIBOPUS) ? "libopus" : "mediacodec";
	}

	char json[2048];
	snprintf(json, sizeof(json),
		"{\"decoderName\":\"%s\",\"decoderFallback\":%s,\"decodedFrames\":%llu,\"firstFrameMs\":%.2f,\"avgDecodeMs\":%.2f,\"surfaceSwaps\":%llu,"
		"\"framesDroppedQueue\":%llu,\"framesDroppedOutput\":%llu,"
		"\"videoStatsValid\":%s,\"completedFps\":%.2f,\"completedBitrateBps\":%llu,\"targetBitrateBps\":%lld,"
		"\"audioBackend\":\"%s\",\"audioApi\":\"%s\",\"oboeSharing\":\"%s\",\"framesPerBurst\":%d,\"bufferSizeFrames\":%d,"
		"\"xrunCount\":%llu,\"reopenCount\":%llu,\"neonFecEnabled\":%s,\"adpfActive\":%s,\"recvmmsgEnabled\":%s,"
		"\"reorderTimeoutUs\":%d,\"fecEarlyFlush\":%s,\"audioPrefillFrames\":%d,\"lowLatencyMode\":%d,"
		"\"effectiveContentFps\":%.2f,\"lowCadenceMs\":%llu,"
		"\"feedbackStateCount\":%llu,\"feedbackStateAvgUs\":%.1f,\"feedbackStateMaxUs\":%llu,\"feedbackStateLastUs\":%llu,"
		"\"feedbackHistoryCount\":%llu,\"feedbackHistoryAvgUs\":%.1f,\"feedbackHistoryMaxUs\":%llu,\"feedbackHistoryLastUs\":%llu}",
		codec_name, fallback_used ? "true" : "false", (unsigned long long)decoded_frames, first_frame_ms, avg_dec_us / 1000.0, (unsigned long long)swaps,
		(unsigned long long)dropped_queue, (unsigned long long)dropped_output,
		vstats.valid ? "true" : "false", vstats.valid ? vstats.completed_fps : -1.0,
		(unsigned long long)(vstats.valid ? vstats.completed_bitrate_bps : 0),
		vstats.target_bitrate_valid ? (long long)vstats.target_bitrate_bps : -1LL,
		audio_backend, astats.audio_api, astats.sharing_mode, astats.frames_per_burst, astats.buffer_size_frames,
		(unsigned long long)astats.xrun_count, (unsigned long long)astats.reopen_count,
		chiaki_runtime_tuning_is_neon_fec_enabled() ? "true" : "false",
		android_chiaki_adpf_is_active() ? "true" : "false",
		chiaki_runtime_tuning_get_recvmmsg_enabled() ? "true" : "false",
		chiaki_runtime_tuning_get_reorder_timeout_us(),
		chiaki_runtime_tuning_get_fec_early_flush() ? "true" : "false",
		chiaki_runtime_tuning_get_audio_prefill_frames(),
		chiaki_runtime_tuning_get_low_latency_mode(),
		effective_fps,
		(unsigned long long)low_cadence_ms,
		(unsigned long long)fb_stats.state.count, fb_stats.state.average_us, (unsigned long long)fb_stats.state.max_us, (unsigned long long)fb_stats.state.last_us,
		(unsigned long long)fb_stats.history.count, fb_stats.history.average_us, (unsigned long long)fb_stats.history.max_us, (unsigned long long)fb_stats.history.last_us);
	return jnistr_from_utf8(env, json);
}

JNIEXPORT void JNICALL JNI_FCN(nativeSetRuntimeKnobs)(JNIEnv *env, jobject obj,
		jint reorder_timeout_us, jboolean fec_early_flush, jint audio_prefill_frames,
		jint low_latency_mode, jint audio_backend, jint oboe_sharing_mode, jboolean recvmmsg_enabled)
{
	(void)env; (void)obj;
	chiaki_runtime_tuning_set_reorder_timeout_us(reorder_timeout_us);
	chiaki_runtime_tuning_set_fec_early_flush((bool)fec_early_flush);
	chiaki_runtime_tuning_set_audio_prefill_frames(audio_prefill_frames);
	chiaki_runtime_tuning_set_low_latency_mode(low_latency_mode);
	chiaki_runtime_tuning_set_audio_backend(audio_backend);
	chiaki_runtime_tuning_set_oboe_sharing_mode(oboe_sharing_mode);
	chiaki_runtime_tuning_set_recvmmsg_enabled((bool)recvmmsg_enabled);
}

JNIEXPORT jstring JNICALL JNI_FCN(nativeRunVideoSelftest)(JNIEnv *env, jobject obj, jobject surface, jboolean hevc)
{
	(void)obj;
	char codec_name[128] = "unknown";
	double first_ms = 0.0;
	bool fallback_used = false;
	bool ok = android_chiaki_video_run_selftest(env, surface, hevc, &global_log, codec_name, sizeof(codec_name), &first_ms, &fallback_used);
	char json[320];
	snprintf(json, sizeof(json),
		"{\"ok\":%s,\"mime\":\"%s\",\"codecName\":\"%s\",\"firstFrameMs\":%.2f,\"fallbackUsed\":%s}",
		ok ? "true" : "false",
		hevc ? "video/hevc" : "video/avc",
		codec_name,
		first_ms,
		fallback_used ? "true" : "false");
	return jnistr_from_utf8(env, json);
}

JNIEXPORT jstring JNICALL JNI_FCN(nativeRunAudioSelftest)(JNIEnv *env, jobject obj)
{
	(void)obj;
	AndroidChiakiAudioStats stats = { 0 };
	double open_ms = 0.0;
	bool ok = android_chiaki_audio_run_selftest(&global_log, &stats, &open_ms);
	char json[384];
	snprintf(json, sizeof(json),
		"{\"ok\":%s,\"audioApi\":\"%s\",\"sharingMode\":\"%s\",\"framesPerBurst\":%d,\"bufferSizeFrames\":%d,\"openMs\":%.2f,\"xrunCount\":%llu}",
		ok ? "true" : "false",
		stats.audio_api,
		stats.sharing_mode,
		stats.frames_per_burst,
		stats.buffer_size_frames,
		open_ms,
		(unsigned long long)stats.xrun_count);
	return jnistr_from_utf8(env, json);
}

JNIEXPORT void JNICALL JNI_FCN(sessionSetHapticsEnabled)(JNIEnv *env, jobject obj, jlong ptr, jboolean enabled)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session) return;
	ChiakiAudioSink sink = { 0 };
	if(enabled)
	{
		sink.user = session;
		sink.header_cb = android_chiaki_haptics_header_cb;
		sink.frame_cb = android_chiaki_haptics_frame_cb;
	}
	chiaki_session_set_haptics_sink(&session->session, &sink);
}

JNIEXPORT void JNICALL JNI_FCN(sessionSetDisplaySinkEnabled)(JNIEnv *env, jobject obj, jlong ptr, jboolean enabled)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)ptr;
	if(!session) return;
	ChiakiCtrlDisplaySink sink = { 0 };
	if(enabled)
	{
		sink.user = session;
		sink.cantdisplay_cb = android_chiaki_cant_display_cb;
	}
	chiaki_session_ctrl_set_display_sink(&session->session, &sink);
}

/* ============================================================================
 * Microphone / ChiakiAudioSender
 * ============================================================================ */

JNIEXPORT jlong JNICALL JNI_FCN(audioSenderCreate)(JNIEnv *env, jobject obj, jlong session_ptr)
{
	AndroidChiakiSession *session = (AndroidChiakiSession *)session_ptr;
	if(!session) return 0;
	ChiakiAudioSender *sender = chiaki_audio_sender_new(session->log, &session->session);
	return (jlong)sender;
}

JNIEXPORT void JNICALL JNI_FCN(audioSenderFree)(JNIEnv *env, jobject obj, jlong ptr)
{
	ChiakiAudioSender *sender = (ChiakiAudioSender *)ptr;
	if(sender)
		chiaki_audio_sender_free(sender);
}

JNIEXPORT void JNICALL JNI_FCN(audioSenderPushOpus)(JNIEnv *env, jobject obj, jlong ptr, jbyteArray opus_data, jint size)
{
	ChiakiAudioSender *sender = (ChiakiAudioSender *)ptr;
	if(!sender || !opus_data || size <= 0) return;
	jsize len = E->GetArrayLength(env, opus_data);
	if(size > len) size = len;
	jbyte *bytes = E->GetByteArrayElements(env, opus_data, NULL);
	if(bytes)
	{
		chiaki_audio_sender_opus_data(sender, (uint8_t *)bytes, (size_t)size);
		E->ReleaseByteArrayElements(env, opus_data, bytes, JNI_ABORT);
	}
}

/* ============================================================================
 * Holepunch / Remote Play over Internet
 * ============================================================================ */

JNIEXPORT jstring JNICALL JNI_FCN(holepunchGenerateClientDeviceUid)(JNIEnv *env, jobject obj)
{
	char duid[CHIAKI_DUID_STR_SIZE] = { 0 };
	size_t out_size = sizeof(duid);
	ChiakiErrorCode err = chiaki_holepunch_generate_client_device_uid(duid, &out_size);
	if(err != CHIAKI_ERR_SUCCESS)
		return NULL;
	return E->NewStringUTF(env, duid);
}

JNIEXPORT jobjectArray JNICALL JNI_FCN(holepunchListDevices)(JNIEnv *env, jobject obj, jstring token_java, jint console_type)
{
	if(!token_java) return NULL;
	const char *token = E->GetStringUTFChars(env, token_java, NULL);
	ChiakiHolepunchDeviceInfo *devices = NULL;
	size_t device_count = 0;
	ChiakiErrorCode err = chiaki_holepunch_list_devices(token, (ChiakiHolepunchConsoleType)console_type, &devices, &device_count, &global_log);
	E->ReleaseStringUTFChars(env, token_java, token);
	if(err != CHIAKI_ERR_SUCCESS)
		return NULL;

	jclass str_class = E->FindClass(env, "java/lang/String");
	jobjectArray arr = E->NewObjectArray(env, (jsize)device_count, str_class, NULL);
	for(size_t i = 0; i < device_count; i++)
	{
		char hex_uid[65] = { 0 };
		for(size_t b = 0; b < 32; b++)
			snprintf(hex_uid + b * 2, 3, "%02x", devices[i].device_uid[b]);
		char entry[256];
		snprintf(entry, sizeof(entry), "%d|%.*s|%s|%d",
				 (int)devices[i].type,
				 (int)sizeof(devices[i].device_name), devices[i].device_name,
				 hex_uid,
				 devices[i].remoteplay_enabled ? 1 : 0);
		jstring s = jnistr_from_ascii(env, entry);
		E->SetObjectArrayElement(env, arr, (jsize)i, s);
		E->DeleteLocalRef(env, s);
	}
	if(devices)
		chiaki_holepunch_free_device_list(&devices);
	return arr;
}

JNIEXPORT jlong JNICALL JNI_FCN(holepunchSessionInit)(JNIEnv *env, jobject obj, jstring token_java)
{
	if(!token_java) return 0;
	const char *token = E->GetStringUTFChars(env, token_java, NULL);
	ChiakiHolepunchSession hp = chiaki_holepunch_session_init(token, &global_log);
	E->ReleaseStringUTFChars(env, token_java, token);
	return (jlong)hp;
}

JNIEXPORT void JNICALL JNI_FCN(holepunchSessionFini)(JNIEnv *env, jobject obj, jlong ptr)
{
	ChiakiHolepunchSession hp = (ChiakiHolepunchSession)ptr;
	if(hp)
		chiaki_holepunch_session_fini(hp);
}

JNIEXPORT jint JNICALL JNI_FCN(holepunchSessionCreate)(JNIEnv *env, jobject obj, jlong ptr)
{
	ChiakiHolepunchSession hp = (ChiakiHolepunchSession)ptr;
	if(!hp) return CHIAKI_ERR_INVALID_DATA;
	return (jint)chiaki_holepunch_session_create(hp);
}

JNIEXPORT jint JNICALL JNI_FCN(holepunchSessionStart)(JNIEnv *env, jobject obj, jlong ptr, jbyteArray console_uid, jint console_type)
{
	ChiakiHolepunchSession hp = (ChiakiHolepunchSession)ptr;
	if(!hp || !console_uid) return CHIAKI_ERR_INVALID_DATA;
	jbyte *bytes = E->GetByteArrayElements(env, console_uid, NULL);
	if(!bytes) return CHIAKI_ERR_MEMORY;
	ChiakiErrorCode err = chiaki_holepunch_session_start(hp, (const uint8_t *)bytes, (ChiakiHolepunchConsoleType)console_type);
	E->ReleaseByteArrayElements(env, console_uid, bytes, JNI_ABORT);
	return (jint)err;
}

JNIEXPORT jint JNICALL JNI_FCN(holepunchSessionCreateOffer)(JNIEnv *env, jobject obj, jlong ptr)
{
	ChiakiHolepunchSession hp = (ChiakiHolepunchSession)ptr;
	if(!hp) return CHIAKI_ERR_INVALID_DATA;
	return (jint)holepunch_session_create_offer(hp);
}

JNIEXPORT jint JNICALL JNI_FCN(holepunchSessionPunchHole)(JNIEnv *env, jobject obj, jlong ptr, jint port_type)
{
	ChiakiHolepunchSession hp = (ChiakiHolepunchSession)ptr;
	if(!hp) return CHIAKI_ERR_INVALID_DATA;
	return (jint)chiaki_holepunch_session_punch_hole(hp, (ChiakiHolepunchPortType)port_type);
}

JNIEXPORT void JNICALL JNI_FCN(holepunchSessionCancel)(JNIEnv *env, jobject obj, jlong ptr, jboolean stop_thread)
{
	ChiakiHolepunchSession hp = (ChiakiHolepunchSession)ptr;
	if(hp)
		chiaki_holepunch_main_thread_cancel(hp, (bool)stop_thread);
}

JNIEXPORT jint JNICALL JNI_FCN(holepunchSessionUpnpDiscover)(JNIEnv *env, jobject obj, jlong ptr)
{
	ChiakiHolepunchSession hp = (ChiakiHolepunchSession)ptr;
	if(!hp) return CHIAKI_ERR_INVALID_DATA;
	return (jint)chiaki_holepunch_upnp_discover(hp);
}

JNIEXPORT void JNICALL JNI_FCN(holepunchSessionConfigurePortGuessing)(JNIEnv *env, jobject obj, jlong ptr, jboolean force, jint ports, jint socks, jstring ws_fqdn_override)
{
	ChiakiHolepunchSession hp = (ChiakiHolepunchSession)ptr;
	if(!hp) return;
	chiaki_holepunch_session_force_port_guessing(hp, (bool)force);
	if(ports > 0)
		chiaki_holepunch_session_set_port_guessing_ports(hp, (int)ports);
	if(socks > 0)
		chiaki_holepunch_session_set_port_guessing_socks(hp, (int)socks);
	if(ws_fqdn_override)
	{
		const char *fqdn = E->GetStringUTFChars(env, ws_fqdn_override, NULL);
		chiaki_holepunch_session_set_ws_fqdn_override(hp, fqdn);
		E->ReleaseStringUTFChars(env, ws_fqdn_override, fqdn);
	}
}

JNIEXPORT jboolean JNICALL JNI_FCN(holepunchSessionGetStunAllocation)(JNIEnv *env, jobject obj, jlong ptr, jintArray out_result)
{
	ChiakiHolepunchSession hp = (ChiakiHolepunchSession)ptr;
	if(!hp || !out_result || E->GetArrayLength(env, out_result) < 2)
		return JNI_FALSE;
	int32_t inc = 0;
	bool rnd = false;
	if(!chiaki_holepunch_session_get_stun_allocation(hp, &inc, &rnd))
		return JNI_FALSE;
	jint buf[2] = { (jint)inc, rnd ? 1 : 0 };
	E->SetIntArrayRegion(env, out_result, 0, 2, buf);
	return JNI_TRUE;
}

JNIEXPORT jstring JNICALL JNI_FCN(holepunchSessionGetSelectedAddr)(JNIEnv *env, jobject obj, jlong ptr)
{
	ChiakiHolepunchSession hp = (ChiakiHolepunchSession)ptr;
	if(!hp) return NULL;
	char ip[INET6_ADDRSTRLEN] = { 0 };
	chiaki_get_ps_selected_addr(hp, ip);
	uint16_t port = chiaki_get_ps_ctrl_port(hp);
	char out[INET6_ADDRSTRLEN + 16];
	snprintf(out, sizeof(out), "%s:%u", ip, (unsigned)port);
	return E->NewStringUTF(env, out);
}

/* ============================================================================
 * Orientation / Motion Sensor Tracker
 * ============================================================================ */

typedef struct android_orientation_tracker_t
{
	ChiakiOrientationTracker tracker;
	ChiakiAccelNewZero accel_zero;
	bool accel_zero_applied;
} AndroidOrientationTracker;

JNIEXPORT jlong JNICALL JNI_FCN(orientationTrackerCreate)(JNIEnv *env, jobject obj)
{
	AndroidOrientationTracker *ot = CHIAKI_NEW(AndroidOrientationTracker);
	if(!ot) return 0;
	memset(ot, 0, sizeof(*ot));
	chiaki_orientation_tracker_init(&ot->tracker);
	chiaki_accel_new_zero_set_inactive(&ot->accel_zero, false);
	ot->accel_zero_applied = false;
	return (jlong)ot;
}

JNIEXPORT void JNICALL JNI_FCN(orientationTrackerFree)(JNIEnv *env, jobject obj, jlong ptr)
{
	AndroidOrientationTracker *ot = (AndroidOrientationTracker *)ptr;
	if(ot)
		free(ot);
}

JNIEXPORT void JNICALL JNI_FCN(orientationTrackerUpdate)(JNIEnv *env, jobject obj, jlong ptr, jfloat gx, jfloat gy, jfloat gz, jfloat ax, jfloat ay, jfloat az, jint timestamp_us, jfloatArray out_quat)
{
	AndroidOrientationTracker *ot = (AndroidOrientationTracker *)ptr;
	if(!ot) return;
	chiaki_orientation_tracker_update(&ot->tracker, gx, gy, gz, ax, ay, az, &ot->accel_zero, ot->accel_zero_applied, (uint32_t)timestamp_us);
	if(out_quat && E->GetArrayLength(env, out_quat) >= 4)
	{
		jfloat q[4] = { ot->tracker.orient.x, ot->tracker.orient.y, ot->tracker.orient.z, ot->tracker.orient.w };
		E->SetFloatArrayRegion(env, out_quat, 0, 4, q);
	}
}

JNIEXPORT void JNICALL JNI_FCN(orientationTrackerSetAccelZero)(JNIEnv *env, jobject obj, jlong ptr, jboolean active, jfloat ax, jfloat ay, jfloat az, jboolean real_accel)
{
	AndroidOrientationTracker *ot = (AndroidOrientationTracker *)ptr;
	if(!ot) return;
	ot->accel_zero_applied = (bool)active;
	if(active)
		chiaki_accel_new_zero_set_active(&ot->accel_zero, ax, ay, az, (bool)real_accel);
	else
		chiaki_accel_new_zero_set_inactive(&ot->accel_zero, (bool)real_accel);
}
