import Shared
import SwiftUI

@main
struct TodoApp: App {
  init() {
    Todos.shared.open()
  }

  var body: some Scene {
    WindowGroup {
      NavigationStack {
        ListsView()
      }
    }
  }
}
