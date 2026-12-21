/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import platform.UIKit.UIDevice

internal actual fun defaultDeviceName(): String = UIDevice.currentDevice.name
