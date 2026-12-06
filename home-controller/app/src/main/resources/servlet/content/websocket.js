class SimpleWebSocket {
    // Create web socket
    constructor(url) {
        this.url = url;
        this.connect();
    }

    // Connect - not to be called by users
    connect() {
        var self = this;
        this.ws = new WebSocket(this.url);
        this.ws.onopen = function() {
            self.onopen();
        }
        this.ws.onmessage = function(event) {
            self.onmessage(JSON.parse(event.data));
        }
        this.ws.onclose = function(event) {
            self.onclose();
            // Wait and reconnect
            setTimeout(function() { self.connect(); }, 1000);
        };
    }

    // Override this method to handle received json message
    onmessage(json) {}

    // Override to learn that the connection is open
    onopen() {}

    // Override to learn that the connection was closed or could not be opened; called again after every failed reconnect
    onclose() {}

    isOpen() {
        return this.ws.readyState === WebSocket.OPEN;
    }

    // Send message to server
    send(message) {
        this.ws.send(message);
    }    
}
