# Copyright (C) 2022 DEV47APPS, github.com/dev47apps

ifdef ANCAM_OVERRIDE
INCLUDES += -Isrc/ui
SRC      += src/ui/AddDevice.cpp
SRC      += src/ui/moc_AddDevice.cpp
SRC      += src/ui/uic_AddDevice.h

src/ui/uic_AddDevice.h: src/ui/AddDevice.ui
	$(UIC) -o $@ $^

src/ui/moc_AddDevice.cpp: src/ui/AddDevice.h
	$(MOC) -o $@ $^

.PHONY: install
install: /opt/ancam-obs-client/bin/64bit/droidcam
	sudo cp $(LIB_DLL) /opt/ancam-obs-client/obs-plugins/64bit/
	sudo cp -R data/*  /opt/ancam-obs-client/data/obs-plugins/ancam-obs/

#todo - upgrade
$(eval $(call ADD_Lib,Qt5Gui))
$(eval $(call ADD_Lib,Qt5Svg))
$(eval $(call ADD_Lib,Qt5Widgets))
else

$(eval $(call ADD_Lib,Qt6Gui))
$(eval $(call ADD_Lib,Qt6Svg))
$(eval $(call ADD_Lib,Qt6SvgWidgets))
$(eval $(call ADD_Lib,Qt6Widgets))
endif

