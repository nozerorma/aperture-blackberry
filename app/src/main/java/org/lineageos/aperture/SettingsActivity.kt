/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.aperture

import android.hardware.input.InputManager
import android.os.Bundle
import android.util.Log
import android.view.KeyCharacterMap
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.annotation.CallSuper
import androidx.annotation.Px
import androidx.annotation.XmlRes
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreference
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.launch
import org.lineageos.aperture.ext.setOffset
import org.lineageos.aperture.models.HardwareKey
import org.lineageos.aperture.models.Permission
import org.lineageos.aperture.models.PermissionState
import org.lineageos.aperture.repositories.PreferencesRepository.Companion.preferenceStringToGestureAction
import org.lineageos.aperture.repositories.PreferencesRepository.Companion.sharedPreferencesKeyPrefix
import org.lineageos.aperture.utils.StorageUtils
import org.lineageos.aperture.utils.UpdateChecker
import org.lineageos.aperture.repositories.PreferencesRepository.Companion.toPreferenceString
import org.lineageos.aperture.utils.CameraSoundsUtils
import org.lineageos.aperture.utils.PermissionsManager

class SettingsActivity : AppCompatActivity(R.layout.activity_settings) {
    // Views
    private val appBarLayout by lazy { findViewById<AppBarLayout>(R.id.appBarLayout) }
    private val coordinatorLayout by lazy { findViewById<CoordinatorLayout>(R.id.coordinatorLayout) }
    private val toolbar by lazy { findViewById<MaterialToolbar>(R.id.toolbar) }

    // Permissions manager
    private val permissionsManager = PermissionsManager(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Enable edge-to-edge
        enableEdgeToEdge()

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.settings, RootSettingsFragment())
                .commit()
        }

        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
        }
    }

    override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {
        android.R.id.home -> {
            onBackPressedDispatcher.onBackPressed()
            true
        }

        else -> {
            super.onOptionsItemSelected(item)
        }
    }

    abstract class SettingsFragment(
        @XmlRes private val preferencesResId: Int,
    ) : PreferenceFragmentCompat() {
        private val settingsActivity
            get() = activity as SettingsActivity

        protected val permissionsManager
            get() = settingsActivity.permissionsManager

        @Px
        private var appBarOffset = -1

        private val offsetChangedListener = AppBarLayout.OnOffsetChangedListener { _, i ->
            appBarOffset = -i
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)

            settingsActivity.appBarLayout.apply {
                if (appBarOffset != -1) {
                    setOffset(appBarOffset, settingsActivity.coordinatorLayout)
                } else {
                    setExpanded(true, false)
                }

                setLiftOnScrollTargetView(listView)

                addOnOffsetChangedListener(offsetChangedListener)
            }
        }

        override fun onDestroyView() {
            settingsActivity.appBarLayout?.apply {
                removeOnOffsetChangedListener(offsetChangedListener)

                setLiftOnScrollTargetView(null)
            }

            super.onDestroyView()
        }

        @CallSuper
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(preferencesResId, rootKey)
        }

        @CallSuper
        override fun onCreateRecyclerView(
            inflater: LayoutInflater,
            parent: ViewGroup,
            savedInstanceState: Bundle?
        ) = super.onCreateRecyclerView(inflater, parent, savedInstanceState).apply {
            clipToPadding = false
            isVerticalScrollBarEnabled = false

            ViewCompat.setOnApplyWindowInsetsListener(this) { _, windowInsets ->
                val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())

                updatePadding(
                    bottom = insets.bottom,
                    left = insets.left,
                    right = insets.right,
                )

                windowInsets
            }
        }
    }

    class RootSettingsFragment : SettingsFragment(R.xml.root_preferences) {
        private val enableZsl by lazy { findPreference<SwitchPreference>("enable_zsl")!! }
        private val photoCaptureMode by lazy {
            findPreference<ListPreference>("photo_capture_mode")!!
        }
        private val saveLocation by lazy { findPreference<SwitchPreference>("save_location") }
        private val shutterSound by lazy { findPreference<SwitchPreference>("shutter_sound") }

        // Remember switches
        private val rememberSettings by lazy {
            findPreference<SwitchPreference>("remember_settings")!!
        }
        private val rememberFormatResolutionCaptureMode by lazy {
            findPreference<SwitchPreference>("remember_format_resolution_capture_mode")!!
        }
        private val rememberHdr by lazy {
            findPreference<SwitchPreference>("remember_hdr")!!
        }
        private val rememberGridStabilization by lazy {
            findPreference<SwitchPreference>("remember_grid_stabilization")!!
        }

        private val photoCaptureModePreferenceChangeListener =
            Preference.OnPreferenceChangeListener { preference, newValue ->
                val currentPhotoCaptureMode = if (preference == photoCaptureMode) {
                    newValue as String
                } else {
                    photoCaptureMode.value
                }

                val enableZslCanBeEnabled = currentPhotoCaptureMode == "minimize_latency"
                enableZsl.isChecked = enableZsl.isChecked && enableZslCanBeEnabled
                enableZsl.isEnabled = enableZslCanBeEnabled

                true
            }

        @Suppress("UnsafeOptInUsageError")
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            super.onCreatePreferences(savedInstanceState, rootKey)

            saveLocation?.let {
                // Reset location back to off if permissions aren't granted
                it.isChecked = it.isChecked && permissionsManager.permissionState(
                    Permission.LOCATION
                ) == PermissionState.GRANTED
                it.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, newValue ->
                        if (newValue as Boolean) {
                            viewLifecycleOwner.lifecycleScope.launch {
                                val result = permissionsManager.requestPermission(
                                    Permission.LOCATION
                                )

                                if (result != PermissionState.GRANTED) {
                                    saveLocation?.isChecked = false
                                    Toast.makeText(
                                        requireContext(),
                                        getString(R.string.save_location_toast),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                        true
                    }
            }
            shutterSound?.isVisible = !CameraSoundsUtils.mustPlaySounds

            // Only offer the SD card when one is inserted (or the option is already on)
            findPreference<SwitchPreference>(StorageUtils.SAVE_TO_SD_CARD_KEY)?.let {
                it.isVisible = it.isChecked ||
                        StorageUtils.sdCardVolumeName(requireContext()) != null
            }

            // Photo capture mode
            photoCaptureMode.onPreferenceChangeListener = photoCaptureModePreferenceChangeListener
            enableZsl.isEnabled = photoCaptureMode.value == "minimize_latency"

            // Remember settings listeners
            setupRememberListeners()

            // Check updates
            findPreference<Preference>("check_updates")?.apply {
                summary = "v${BuildConfig.VERSION_NAME} — ${getString(R.string.bb_check_updates_summary)}"
                onPreferenceClickListener = Preference.OnPreferenceClickListener {
                    Toast.makeText(requireContext(), getString(R.string.bb_update_checking), Toast.LENGTH_SHORT).show()
                    viewLifecycleOwner.lifecycleScope.launch {
                        val update = UpdateChecker.checkUpdate(BuildConfig.VERSION_NAME)
                        if (update != null) {
                            UpdateChecker.showUpdateDialog(requireContext(), update)
                        } else {
                            Toast.makeText(
                                requireContext(),
                                getString(R.string.bb_update_latest, BuildConfig.VERSION_NAME),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    true
                }
            }
        }

        private var isUpdatingRemember = false

        private fun setupRememberListeners() {
            val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())

            // Master switch: toggles all sub-switches
            rememberSettings.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    if (isUpdatingRemember) return@OnPreferenceChangeListener true
                    isUpdatingRemember = true

                    val enabled = newValue as Boolean
                    rememberFormatResolutionCaptureMode.isChecked = enabled
                    rememberHdr.isChecked = enabled
                    rememberGridStabilization.isChecked = enabled

                    if (!enabled) {
                        resetAllRememberedValues(prefs)
                    }

                    isUpdatingRemember = false
                    true
                }

            // Sub-switch: format, resolution, capture mode
            rememberFormatResolutionCaptureMode.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    if (isUpdatingRemember) return@OnPreferenceChangeListener true
                    val enabled = newValue as Boolean
                    if (!enabled) {
                        resetFormatResolutionCaptureMode(prefs)
                    }
                    updateMasterSwitch()
                    true
                }

            // Sub-switch: HDR
            rememberHdr.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    if (isUpdatingRemember) return@OnPreferenceChangeListener true
                    val enabled = newValue as Boolean
                    if (!enabled) {
                        prefs.edit { putBoolean("use_photo_jpeg_ultra_hdr", true) }
                    }
                    updateMasterSwitch()
                    true
                }

            // Sub-switch: grid and stabilization
            rememberGridStabilization.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    if (isUpdatingRemember) return@OnPreferenceChangeListener true
                    val enabled = newValue as Boolean
                    if (!enabled) {
                        prefs.edit {
                            putString("last_grid_mode", "off")
                            putBoolean("video_stabilization", true)
                        }
                    }
                    updateMasterSwitch()
                    true
                }
        }

        private fun updateMasterSwitch() {
            if (isUpdatingRemember) return
            isUpdatingRemember = true

            val allSubEnabled = rememberFormatResolutionCaptureMode.isChecked &&
                    rememberHdr.isChecked &&
                    rememberGridStabilization.isChecked
            if (rememberSettings.isChecked != allSubEnabled) {
                rememberSettings.isChecked = allSubEnabled
            }

            isUpdatingRemember = false
        }

        private fun resetAllRememberedValues(prefs: android.content.SharedPreferences) {
            prefs.edit {
                putString("last_camera_facing", "back")
                putString("last_camera_mode", "photo")
                putString("last_grid_mode", "off")
                putString("aspect_ratio", "4_3")
                putString("photo_capture_mode", "minimize_latency")
                putBoolean("enable_zsl", false)
                putBoolean("use_photo_jpeg_ultra_hdr", true)
                putBoolean("enable_raw_image_capture", false)
                putBoolean("enable_arco_multi_frame", false)
                putBoolean("disable_jpeg_with_raw", false)
                putBoolean("video_stabilization", true)
            }
        }

        private fun resetFormatResolutionCaptureMode(prefs: android.content.SharedPreferences) {
            prefs.edit {
                putString("aspect_ratio", "4_3")
                putString("photo_capture_mode", "minimize_latency")
                putBoolean("enable_zsl", false)
                putBoolean("enable_raw_image_capture", false)
                putBoolean("enable_arco_multi_frame", false)
                putBoolean("disable_jpeg_with_raw", false)
            }
        }
    }

    class GesturesSettingsFragment : SettingsFragment(R.xml.gestures_preferences) {
        // Preferences
        private val singleButtonsPreferenceCategory by lazy {
            findPreference<PreferenceCategory>("single_buttons")
        }

        // Input device listener
        private val inputDeviceListener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) {
                recheckKeys()
            }

            override fun onInputDeviceRemoved(deviceId: Int) {
                recheckKeys()
            }

            override fun onInputDeviceChanged(deviceId: Int) {
                recheckKeys()
            }
        }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            super.onCreatePreferences(savedInstanceState, rootKey)

            val context = requireContext()

            for (hardwareKey in HardwareKey.entries) {
                val actionPreference = ListPreference(context, null).apply {
                    key = hardwareKey.actionSharedPreferenceKey
                    setTitle(hardwareKey.actionPreferenceTitleStringResId)
                    setDialogTitle(hardwareKey.actionPreferenceTitleStringResId)
                    when {
                        hardwareKey.supportsDefault && hardwareKey.isTwoWayKey -> {
                            setEntries(R.array.gesture_actions_entries)
                            setEntryValues(R.array.gesture_actions_values)
                        }

                        hardwareKey.supportsDefault && !hardwareKey.isTwoWayKey -> {
                            setEntries(R.array.gesture_actions_no_two_way_entries)
                            setEntryValues(R.array.gesture_actions_no_two_way_values)
                        }

                        !hardwareKey.supportsDefault && hardwareKey.isTwoWayKey -> {
                            setEntries(R.array.gesture_actions_no_two_way_entries)
                            setEntryValues(R.array.gesture_actions_no_two_way_values)
                        }

                        else -> {
                            setEntries(R.array.gesture_actions_no_default_no_two_way_entries)
                            setEntryValues(R.array.gesture_actions_no_default_no_two_way_values)
                        }
                    }
                    setDefaultValue(hardwareKey.defaultAction.toPreferenceString())
                    isIconSpaceReserved = false
                    summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
                }

                if (!hardwareKey.isTwoWayKey) {
                    singleButtonsPreferenceCategory?.addPreference(actionPreference)
                } else {
                    val invertPreference = SwitchPreference(context, null).apply {
                        key = hardwareKey.invertSharedPreferenceKey
                        setTitle(hardwareKey.invertPreferenceTitleStringResId!!)
                        setSummary(hardwareKey.invertPreferenceSummaryStringResId!!)
                        setDefaultValue(false)
                        isIconSpaceReserved = false
                    }

                    val keyCategory = PreferenceCategory(context, null).apply {
                        key = hardwareKey.sharedPreferencesKeyPrefix
                        setTitle(hardwareKey.preferenceCategoryTitleStringResId!!)
                        isIconSpaceReserved = false
                    }

                    preferenceScreen.addPreference(keyCategory)

                    keyCategory.addPreference(actionPreference)
                    keyCategory.addPreference(invertPreference)

                    actionPreference.setOnPreferenceChangeListener { _, newValue ->
                        val value = newValue as String
                        val gestureAction = preferenceStringToGestureAction(value) ?: run {
                            Log.wtf(LOG_TAG, "Got invalid gesture action $value")
                            null
                        }

                        val enableInvert = gestureAction?.isTwoWayAction ?: true

                        invertPreference.isEnabled = enableInvert
                        if (!enableInvert) {
                            invertPreference.isChecked = false
                        }

                        true
                    }
                    actionPreference.onPreferenceChangeListener!!.onPreferenceChange(
                        actionPreference, actionPreference.value
                    )
                }
            }

            recheckKeys()
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)

            val inputManager = requireContext().getSystemService(InputManager::class.java)

            recheckKeys()

            inputManager.registerInputDeviceListener(inputDeviceListener, null)
        }

        override fun onDestroyView() {
            val inputManager = requireContext().getSystemService(InputManager::class.java)

            inputManager.unregisterInputDeviceListener(inputDeviceListener)

            super.onDestroyView()
        }

        private fun recheckKeys() {
            var singleKeysPresent = false

            for (hardwareKey in HardwareKey.entries) {
                val present = KeyCharacterMap.deviceHasKeys(
                    mutableListOf(hardwareKey.firstKeycode).apply {
                        hardwareKey.secondKeycode?.let {
                            add(it)
                        }
                    }.toIntArray()
                ).all { it }

                if (hardwareKey.isTwoWayKey) {
                    val keyCategory = findPreference<PreferenceCategory>(
                        hardwareKey.sharedPreferencesKeyPrefix
                    )

                    keyCategory?.isVisible = present
                } else {
                    val actionPreference = findPreference<ListPreference>(
                        hardwareKey.actionSharedPreferenceKey
                    )

                    actionPreference?.isVisible = present

                    singleKeysPresent = singleKeysPresent || present
                }
            }

            singleButtonsPreferenceCategory?.isVisible = singleKeysPresent
        }

        private val HardwareKey.actionSharedPreferenceKey: String
            get() = "${sharedPreferencesKeyPrefix}_action"

        private val HardwareKey.invertSharedPreferenceKey: String
            get() = "${sharedPreferencesKeyPrefix}_invert"
    }

    class ProcessingSettingsFragment : SettingsFragment(R.xml.processing_preferences)

    companion object {
        private val LOG_TAG = SettingsActivity::class.simpleName!!
    }
}
