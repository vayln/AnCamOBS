/*
Copyright (C) 2023 DEV47APPS, github.com/dev47apps

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 2 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <http://www.gnu.org/licenses/>.
*/
extern "C" {
#include <libavcodec/avcodec.h>
}

#if ANCAM_OVERRIDE
#define ENABLE_GUI 1
#endif

#if ENABLE_GUI
#include <QAction>
#include <QMainWindow>
#include <QMessageBox>
#include <util/config-file.h>
#include "obs-frontend-api.h"
QMainWindow *main_window = NULL;
static char bindIP1[64] = { 0 };
static char bindIP2[64] = { 0 };

#if ANCAM_OVERRIDE
#include "AddDevice.h"
AddDevice* addDevUI = NULL;
#endif

#endif /* ENABLE_GUI */

#include "plugin.h"
#include "source.h"
#include "plugin_properties.h"

const char* bindIP = NULL;
char os_name_version[64];
struct obs_source_info ancam_obs_info;

#if ANCAM_OVERRIDE
static const char *ancam_signals[] = {
    "void ancam_connect(ptr source)",
    "void ancam_disconnect(ptr source)",
    NULL,
};

void ancam_signal(obs_source_t* source, const char* signal) {
    calldata_t cd;
    calldata_init(&cd);
    calldata_set_ptr(&cd, "source", source);
    signal_handler_signal(obs_get_signal_handler(), signal, &cd);
    calldata_free(&cd);
}
#endif


static const char *plugin_getname(void *data) {
    UNUSED_PARAMETER(data);
    #if ANCAM_OVERRIDE
    return "AnCamOBS";
    #else
    return obs_module_text("AnCamOBS");
    #endif
}

#if ENABLE_GUI
static inline void swap_bindIP() {
    config_t *obs_config_profile = obs_frontend_get_profile_config();
    if (obs_config_profile) {
        char *dest = bindIP == bindIP1 ? bindIP2 : bindIP1;
        const char *ip = config_get_string(obs_config_profile, "Output", "BindIP");

        if (strcmp(ip, "default") == 0) {
            bindIP = NULL;
        } else {
            strncpy(dest, ip, sizeof(bindIP1));
            bindIP = (const char*) dest;
        }
        blog(LOG_INFO, "[ancam-obs] using bindIP '%s'", bindIP);
    }
}
#endif

OBS_DECLARE_MODULE()
OBS_MODULE_AUTHOR("AnCamOBS")
OBS_MODULE_USE_DEFAULT_LOCALE("ancam-obs", "en-US")
MODULE_EXPORT const char *obs_module_description(void) {
    return "Use your Android phone as a clean, watermark-free camera source with the AnCamOBS app.";
}

MODULE_EXPORT const char *obs_module_name(void) {
    return "AnCamOBS";
}

bool obs_module_load(void) {
    memset(os_name_version, 0, sizeof(os_name_version));
    memset(&ancam_obs_info, 0, sizeof(struct obs_source_info));

    if (AV_VERSION_MAJOR(avcodec_version()) > LIBAVCODEC_VERSION_MAJOR) {
        blog(LOG_ERROR, "[ancam-obs] libavcodec version %u is too high (<= %d required for this release).",
            AV_VERSION_MAJOR(avcodec_version()), LIBAVCODEC_VERSION_MAJOR);
        return false;
    }

    ancam_obs_info.id           = "ancam_obs";
    ancam_obs_info.type         = OBS_SOURCE_TYPE_INPUT;
    ancam_obs_info.output_flags = OBS_SOURCE_DO_NOT_DUPLICATE | OBS_SOURCE_AUDIO | OBS_SOURCE_ASYNC_VIDEO;
    ancam_obs_info.get_name     = plugin_getname;
    ancam_obs_info.create       = source_create;
    ancam_obs_info.destroy      = source_destroy;
    ancam_obs_info.show         = source_show;
    ancam_obs_info.hide         = source_hide;
    ancam_obs_info.activate     = source_show_main;
    ancam_obs_info.deactivate   = source_hide_main;
    ancam_obs_info.update       = source_update;
    ancam_obs_info.icon_type    = OBS_ICON_TYPE_CAMERA;
    ancam_obs_info.get_defaults = source_defaults;
    ancam_obs_info.get_properties = source_properties;
    obs_register_source(&ancam_obs_info);

    #if ANCAM_OVERRIDE
    signal_handler_add_array(obs_get_signal_handler(), ancam_signals);
    #endif

    #if ENABLE_GUI
    main_window = (QMainWindow *)obs_frontend_get_main_window();

    #ifdef __GNUC__
    #pragma GCC diagnostic push
    #pragma GCC diagnostic ignored "-Wswitch"
    #endif

    obs_frontend_add_event_callback([] (enum obs_frontend_event event, void*) {
        switch (event) {
            case OBS_FRONTEND_EVENT_FINISHED_LOADING:
            case OBS_FRONTEND_EVENT_PROFILE_CHANGED:
                swap_bindIP();
                break;
        }
    }, NULL);

    #ifdef __GNUC__
    #pragma GCC diagnostic pop
    #endif
    #endif

    #if ANCAM_OVERRIDE
    obs_frontend_push_ui_translation(obs_module_get_string);
    addDevUI = new AddDevice(main_window);
    obs_frontend_pop_ui_translation();

    QAction *tools_menu_action = (QAction*)obs_frontend_add_tools_menu_qaction("AnCamOBS");
    tools_menu_action->connect(tools_menu_action, &QAction::triggered, [] () {
        addDevUI->ShowHideDevicePicker(1);
    });
    #endif

    get_os_name_version(os_name_version, sizeof(os_name_version));
    blog(LOG_INFO, "[ancam-obs] module loaded release %s (%s)",
        PLUGIN_VERSION_STR, os_name_version);
    return true;
}

void obs_module_unload(void) {
}
