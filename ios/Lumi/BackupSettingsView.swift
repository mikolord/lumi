import SwiftUI
import Photos
import PhotosUI

struct BackupSettingsView: View {
    @EnvironmentObject private var backup: BackupManager
    @Environment(\.dismiss) private var dismiss
    @State private var draft = BackupSettings()
    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Label(backup.account?.name ?? "Вход не выполнен", systemImage: "person.crop.circle")
                    Text(backup.account?.origin ?? "Войди в аккаунт в фототеке Lumi.").font(.footnote).foregroundStyle(.secondary)
                }
                Section {
                    Toggle("Сохранять на сервер", isOn: $draft.enabled).disabled(backup.account == nil)
                    Picker("Периодичность", selection: $draft.interval) {
                        ForEach(BackupInterval.allCases) { Text($0.title).tag($0) }
                    }.accessibilityIdentifier("backupInterval")
                    Toggle("Только по Wi-Fi", isOn: $draft.wifiOnly)
                    Toggle("Начинать только на зарядке", isOn: $draft.chargingOnly)
                } header: { Text("Автозагрузка") } footer: {
                    Text("iOS выбирает время фонового запуска с учётом сети, заряда и использования приложения. Точное время не гарантируется. Если принудительно закрыть Lumi, открой её снова для продолжения фоновой загрузки.")
                }
                Section {
                    Toggle("Фотографии", isOn: $draft.photos)
                    Toggle("Видео", isOn: $draft.videos)
                    Toggle("Видео из Live Photos", isOn: $draft.livePhotos).disabled(!draft.photos)
                    NavigationLink("Альбомы", destination: AlbumSelectionView(selection: $draft.albumIDs))
                    Text(draft.albumIDs.isEmpty ? "Все доступные фотографии и видео" : "Выбрано альбомов: \(draft.albumIDs.count)").font(.footnote).foregroundStyle(.secondary)
                } header: { Text("Что загружать") } footer: {
                    Text("Передаются оригиналы без сжатия. Live Photo сохраняется как фотография и отдельный видеокомпонент. Ничего не удаляется с iPhone.")
                }
                Section {
                    LabeledContent("Разрешение", value: permissionTitle)
                    if backup.authorization == .notDetermined {
                        Button("Выбрать доступ к фото") { Task { await backup.requestPhotos() } }
                    } else if backup.authorization == .limited {
                        Button("Изменить выбранные фото") {
                            guard let scene = UIApplication.shared.connectedScenes.first as? UIWindowScene,
                                  let controller = scene.windows.first(where: \.isKeyWindow)?.rootViewController else { return }
                            var presenter = controller
                            while let presented = presenter.presentedViewController { presenter = presented }
                            PHPhotoLibrary.shared().presentLimitedLibraryPicker(from: presenter)
                        }
                    }
                    if backup.authorization == .denied || backup.authorization == .restricted {
                        Button("Открыть настройки Lumi") { UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!) }
                    }
                } header: { Text("Доступ к медиатеке") } footer: { Text("Lumi видит только разрешённые тобой файлы. При ограниченном доступе новые фотографии нужно добавлять в разрешённый выбор вручную.") }
                Section("Состояние") {
                    Text(backup.message).font(.callout)
                    if let backgroundStatus = backup.backgroundStatus { Text(backgroundStatus).font(.footnote).foregroundStyle(.secondary) }
                    LabeledContent("Сохранено", value: String(backup.jobs.filter { $0.state == .completed }.count))
                    LabeledContent("В очереди", value: String(backup.jobs.filter { $0.state != .completed }.count))
                    Button("Загрузить сейчас") { Task { await backup.requestPhotos(); await backup.applySettings(draft); backup.start(force: true) } }.disabled(!draft.enabled || backup.running)
                    Button("Повторить ошибки") { Task { await backup.applySettings(draft); backup.retry() } }.disabled(!draft.enabled || backup.running)
                    NavigationLink("Очередь и ошибки", destination: UploadQueueView())
                }
            }
            .navigationTitle("Резервная копия")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Готово") { Task { if draft.enabled && backup.authorization == .notDetermined { await backup.requestPhotos() }; await backup.applySettings(draft); backup.start(force: false); dismiss() } } } }
            .task { draft = backup.settings; backup.loadAlbums() }
        }
    }
    private var permissionTitle: String {
        switch backup.authorization { case .authorized: "Все фото"; case .limited: "Выбранные фото"; case .denied: "Запрещён"; case .restricted: "Ограничен системой"; default: "Не запрошен" }
    }
}

struct AlbumSelectionView: View {
    @EnvironmentObject private var backup: BackupManager
    @Binding var selection: Set<String>
    var body: some View {
        List {
            Button {
                selection = []
            } label: { HStack { Text("Вся доступная медиатека"); Spacer(); if selection.isEmpty { Image(systemName: "checkmark") } } }
            ForEach(backup.albums, id: \.id) { album in
                Button {
                    if selection.contains(album.id) { selection.remove(album.id) } else { selection.insert(album.id) }
                } label: { HStack { Text(album.title); Spacer(); if selection.contains(album.id) { Image(systemName: "checkmark") } } }
            }
        }.navigationTitle("Альбомы")
    }
}

struct UploadQueueView: View {
    @EnvironmentObject private var backup: BackupManager
    var body: some View {
        List {
            if backup.jobs.isEmpty { ContentUnavailableView("Очередь пуста", systemImage: "icloud.and.arrow.up", description: Text("Включи автозагрузку и выбери доступ к фото.")) }
            ForEach(backup.jobs.filter { $0.state != .completed }.prefix(200)) { job in
                VStack(alignment: .leading, spacing: 6) {
                    Text(job.filename).lineLimit(1)
                    if let progress = backup.progress[job.id] { ProgressView(value: progress) }
                    Text(job.error ?? title(job.state)).font(.caption).foregroundStyle(job.state == .failed ? .red : .secondary)
                }
            }
        }.navigationTitle("Очередь загрузки")
    }
    private func title(_ state: UploadJob.State) -> String {
        switch state { case .waiting: "Ожидает"; case .preparing: "Загрузка оригинала с iPhone или iCloud"; case .uploading: "Передаётся на сервер"; case .completed: "Сохранено"; case .failed: "Нужен повтор" }
    }
}
