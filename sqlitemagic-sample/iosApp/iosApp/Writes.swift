import SwiftUI

@MainActor
final class Writes: ObservableObject {
  @Published var error: String?

  func run(_ operation: @escaping @MainActor () async throws -> Void) {
    Task {
      do {
        try await operation()
      } catch {
        self.error = error.localizedDescription
      }
    }
  }
}

@MainActor
extension View {
  func showsError(of writes: Writes) -> some View {
    alert(
      writes.error ?? "",
      isPresented: Binding(
        get: { writes.error != nil },
        set: { if !$0 { writes.error = nil } }
      )
    ) {}
  }
}
