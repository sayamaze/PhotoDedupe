package com.photodedupe.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.photodedupe.app.ui.PermissionAccessState
import com.photodedupe.app.ui.PhotoDedupeApp
import com.photodedupe.app.ui.PhotoDedupeViewModel
import com.photodedupe.app.ui.theme.PhotoDedupeTheme

class MainActivity : ComponentActivity() {

    private val viewModel: PhotoDedupeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            PhotoDedupeTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val lifecycleOwner = LocalLifecycleOwner.current

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    viewModel.updatePermissionState(checkMediaPermissionState())
                }

                val renameWriteLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartIntentSenderForResult()
                ) { result ->
                    viewModel.onSuffixRenameWriteResult(result.resultCode == Activity.RESULT_OK)
                }

                val deleteRequestLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartIntentSenderForResult()
                ) { result ->
                    viewModel.onSystemDeleteResult(
                        granted = result.resultCode == Activity.RESULT_OK,
                        onRenameWriteRequestReady = { writeSender ->
                            renameWriteLauncher.launch(
                                IntentSenderRequest.Builder(writeSender).build()
                            )
                        }
                    )
                }

                DisposableEffect(lifecycleOwner) {
                    viewModel.updatePermissionState(checkMediaPermissionState())
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            viewModel.updatePermissionState(checkMediaPermissionState())
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                var askedSupplementalPerms by remember { mutableStateOf(false) }
                LaunchedEffect(uiState.permissionState, uiState.includeVideos) {
                    if (!askedSupplementalPerms &&
                        (uiState.permissionState == PermissionAccessState.FULL_ACCESS ||
                            uiState.permissionState == PermissionAccessState.PARTIAL_ACCESS)
                    ) {
                        val missing = buildList {
                            if (ContextCompat.checkSelfPermission(
                                    this@MainActivity,
                                    Manifest.permission.ACCESS_MEDIA_LOCATION
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                add(Manifest.permission.ACCESS_MEDIA_LOCATION)
                            }
                            if (uiState.includeVideos &&
                                ContextCompat.checkSelfPermission(
                                    this@MainActivity,
                                    Manifest.permission.READ_MEDIA_VIDEO
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                add(Manifest.permission.READ_MEDIA_VIDEO)
                            }
                        }
                        if (missing.isNotEmpty()) {
                            askedSupplementalPerms = true
                            permissionLauncher.launch(missing.toTypedArray())
                        }
                    }
                }

                val launchPermissionRequest = {
                    val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        arrayOf(
                            Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_VIDEO,
                            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                            Manifest.permission.ACCESS_MEDIA_LOCATION
                        )
                    } else {
                        arrayOf(
                            Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_VIDEO,
                            Manifest.permission.ACCESS_MEDIA_LOCATION
                        )
                    }
                    permissionLauncher.launch(permissions)
                }

                val openAppSettings = {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                    startActivity(intent)
                }

                PhotoDedupeApp(
                    state = uiState,
                    repository = viewModel.repository,
                    trashManager = viewModel.trashManager,
                    onRequestPermission = launchPermissionRequest,
                    onOpenSystemSettings = openAppSettings,
                    onStartScan = viewModel::startScan,
                    onCancelScan = viewModel::cancelScan,
                    onToggleCompressedDuplicates = viewModel::setIncludeCompressedDuplicates,
                    onToggleIncludeVideos = viewModel::setIncludeVideos,
                    onClearAllSelection = viewModel::clearAllSelection,
                    onTogglePhotoSelection = viewModel::togglePhotoSelection,
                    onKeepOnlyThis = viewModel::keepOnlyThisPhoto,
                    onSelectGroup = viewModel::selectGroupForDetail,
                    onOpenPreview = viewModel::openPreview,
                    onClosePreview = viewModel::closePreview,
                    onOpenTrashBin = viewModel::openTrashBin,
                    onCloseTrashBin = viewModel::closeTrashBin,
                    onRestoreTrashEntries = viewModel::restoreTrashEntries,
                    onDeleteTrashEntries = viewModel::permanentlyDeleteTrashEntries,
                    onToggleClusterExpanded = viewModel::toggleClusterExpanded,
                    onApplyClusterConfig = viewModel::applyClusterConfig,
                    onApplyGlobalConfig = viewModel::applyGlobalConfig,
                    onClearClusterSelection = viewModel::clearClusterSelection,
                    onChangeSortOrder = viewModel::changeSortOrder,
                    onToggleMoveToTrash = viewModel::setMoveToTrash,
                    onRequestDelete = viewModel::requestDeleteConfirmation,
                    onConfirmDelete = {
                        viewModel.prepareSystemDelete { sender ->
                            deleteRequestLauncher.launch(
                                IntentSenderRequest.Builder(sender).build()
                            )
                        }
                    },
                    onDismissDeleteConfirm = viewModel::dismissDeleteConfirmation,
                    onClearBannerMessage = viewModel::clearBannerMessage
                )
            }
        }
    }

    private fun checkMediaPermissionState(): PermissionAccessState {
        val fullGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_MEDIA_IMAGES
        ) == PackageManager.PERMISSION_GRANTED

        if (fullGranted) return PermissionAccessState.FULL_ACCESS

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val partialGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            ) == PackageManager.PERMISSION_GRANTED
            if (partialGranted) return PermissionAccessState.PARTIAL_ACCESS
        }

        return PermissionAccessState.DENIED
    }
}
